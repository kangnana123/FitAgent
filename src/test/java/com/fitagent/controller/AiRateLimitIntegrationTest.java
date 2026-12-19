package com.fitagent.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitagent.config.AiRateLimitConfig;
import com.fitagent.mapper.FitnessAnalysisMapper;
import com.fitagent.mapper.MinioMapper;
import com.fitagent.mapper.RedisRateLimitMapper;
import com.fitagent.service.chat.ChatApplicationService;
import com.fitagent.service.fitness.FitnessAnalysisProducer;
import com.fitagent.service.fitness.FitnessAnalysisService;
import com.fitagent.service.llm.AiRateLimitService;
import com.fitagent.service.llm.LlmService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.data.redis.DataRedisTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@DataRedisTest
@Import({RedisRateLimitMapper.class, AiRateLimitConfig.class, AiRateLimitService.class})
@EnabledIfSystemProperty(named = "rate.integration", matches = "true")
class AiRateLimitIntegrationTest {
    private static final String NAMESPACE = "fitagent:test:" + UUID.randomUUID();
    private static final String PREFIX = NAMESPACE + ":limit:{ai}:";
    private static final AiRateLimitConfig DEFAULTS = new AiRateLimitConfig(5, 5, 30, 30);
    @Autowired StringRedisTemplate redis;
    @Autowired RedisRateLimitMapper buckets;
    @Value("${spring.datasource.url}") String url;
    @Value("${spring.datasource.username}") String username;
    @Value("${spring.datasource.password}") String password;

    /** 隔离本轮测试使用的 Redis 键，避免消耗日常配额。 */
    @DynamicPropertySource
    static void isolate(DynamicPropertyRegistry registry) {
        registry.add("fitagent.rate-limit.namespace", () -> NAMESPACE);
    }

    /** 只删除本测试使用的用户桶和全局桶。 */
    @AfterEach
    void cleanup() {
        var keys = new ArrayList<String>();
        keys.add(PREFIX + "global");
        for (int id = 1; id <= 9; id++) keys.add(PREFIX + "user:" + id);
        redis.delete(keys);
    }

    /** 用户桶耗尽不会扣全局余额，其他用户仍能使用。 */
    @Test
    void userLimitAndExpiry() {
        for (int i = 0; i < 5; i++) assertThat(buckets.acquire(1, DEFAULTS)).isZero();
        var global = redis.opsForHash().entries(PREFIX + "global");
        assertThat(buckets.acquire(1, DEFAULTS)).isEqualTo(12);
        assertThat(redis.opsForHash().entries(PREFIX + "global")).isEqualTo(global);
        assertThat(buckets.acquire(2, DEFAULTS)).isZero();
        assertThat(redis.getExpire(PREFIX + "user:1")).isBetween(118L, 120L);
        assertThat(redis.getExpire(PREFIX + "global")).isBetween(118L, 120L);
    }

    /** 多个客户端同时执行脚本时不超发，耗尽全局桶后不会创建新用户的扣费记录。 */
    @Test
    void concurrentRequestsShareGlobalLimit() throws Exception {
        var start = new CountDownLatch(1);
        var results = new ArrayList<Future<Long>>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 64; i++) {
                int user = i % 8 + 1;
                results.add(executor.submit(() -> {
                    start.await();
                    return buckets.acquire(user, DEFAULTS);
                }));
            }
            start.countDown();
            int accepted = 0;
            for (var result : results) if (result.get() == 0) accepted++;
            assertThat(accepted).isEqualTo(30);
        }
        assertThat(buckets.acquire(9, DEFAULTS)).isBetween(1L, 2L);
        assertThat(redis.hasKey(PREFIX + "user:9")).isFalse();
        for (int id = 1; id <= 8; id++) {
            var units = redis.opsForHash().get(PREFIX + "user:" + id, "units");
            if (units != null) assertThat(Long.parseLong(units.toString())).isNotNegative();
        }
    }

    /** 两个桶都空时返回较长的等待时间，连续拒绝也不会丢失补充进度。 */
    @Test
    void refillUsesElapsedTime() {
        var rules = new AiRateLimitConfig(1, 60, 1, 30);
        assertThat(buckets.acquire(1, rules)).isZero();
        assertThat(buckets.acquire(1, rules)).isEqualTo(2);
        await().atMost(Duration.ofSeconds(4)).until(() -> buckets.acquire(1, rules) == 0);
        assertThat(buckets.acquire(1, rules)).isPositive();
    }

    /** 用单连接临时表验证真实事务回滚，全程不启动 MQ 消费者或模型。 */
    @Test
    void videoAndChatShareQuotaAndRollBackRejectedWork() throws Exception {
        try (var source = new SingleConnectionDataSource(url, username, password, true)) {
            var db = new JdbcTemplate(source);
            prepareTables(db);
            var tasks = new FitnessAnalysisMapper(db);
            var producer = mock(FitnessAnalysisProducer.class);
            var locks = mock(RedissonClient.class);
            var lock = mock(RLock.class);
            when(locks.getLock(anyString())).thenReturn(lock);
            when(lock.tryLock()).thenReturn(true);
            var limits = new AiRateLimitService(buckets, new AiRateLimitConfig(1, 1, 30, 30));
            var analysis = new FitnessAnalysisService(tasks, mock(MinioMapper.class), producer, locks,
                    new TransactionTemplate(new DataSourceTransactionManager(source)), limits);
            var chat = mock(ChatApplicationService.class);
            var model = mock(LlmService.class);
            var mvc = MockMvcBuilders.standaloneSetup(new FitnessAnalysisController(analysis),
                            new ChatController(new ObjectMapper(), model, chat, limits))
                    .setControllerAdvice(new AiRateLimitExceptionHandler()).build();
            String api = "/api/fitness/analysis";
            long id = analysis.start(1, 1).taskId();
            assertThat(analysis.start(1, 1).taskId()).isEqualTo(id);
            mvc.perform(post("/api/chat/stream").sessionAttr("userId", 1L)
                            .contentType(APPLICATION_JSON).content("{\"message\":\"test\"}"))
                    .andExpect(status().isTooManyRequests());
            verifyNoInteractions(chat, model);
            mvc.perform(post(api).sessionAttr("userId", 1L).contentType(APPLICATION_JSON)
                            .content("{\"mediaId\":2}"))
                    .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("RATE_LIMITED"));
            assertThat(tasks.find(1, null, 2L)).isNull();
            db.update("UPDATE fitness_analysis_task SET status='FAILED', current_stage='RETRYABLE', " +
                    "attempts=3, checkpoint_json='{}' WHERE id=?", id);
            mvc.perform(post(api + "/" + id + "/retry").sessionAttr("userId", 1L))
                    .andExpect(status().isTooManyRequests());
            assertThat(analysis.get(1, id).canRetry()).isTrue();
            assertThat(tasks.checkpoint(id)).isEqualTo("{}");
            assertThat(db.queryForObject("SELECT attempts FROM fitness_analysis_task WHERE id=?", Integer.class, id))
                    .isEqualTo(3);
            // 仅破坏隔离的全局桶类型，触发真实 Redis 脚本异常，不影响其他服务。
            redis.opsForValue().set(PREFIX + "global", "wrong-type", Duration.ofSeconds(120));
            mvc.perform(post(api + "/" + id + "/retry").sessionAttr("userId", 1L))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("RATE_LIMIT_UNAVAILABLE"));
            assertThat(analysis.get(1, id).canRetry()).isTrue();
            assertThat(tasks.checkpoint(id)).isEqualTo("{}");
            verify(producer).send(id);
            verifyNoMoreInteractions(producer);
            db.update("UPDATE fitness_analysis_task SET status='PAUSED' WHERE id=?", id);
            assertThat(analysis.resume(1, id, false).status()).isEqualTo("PENDING");
            verify(producer, times(2)).send(id);
            redis.delete(java.util.List.of(PREFIX + "global", PREFIX + "user:1"));
            tasks.sendFailed(id, false);
            assertThat(analysis.resume(1, id, true).status()).isEqualTo("PENDING");
            assertThat(redis.opsForHash().get(PREFIX + "user:1", "units")).isEqualTo("0");
            verify(producer, times(3)).send(id);
        }
    }

    /** 仅复用业务表列定义，临时序列不占用正式任务编号。 */
    private void prepareTables(JdbcTemplate db) {
        db.execute("CREATE TEMP TABLE media_files(id bigint, user_id bigint, md5 text)");
        db.execute("INSERT INTO media_files VALUES (1,1,repeat('a',32)),(2,1,repeat('b',32))");
        db.execute("CREATE TEMP TABLE fitness_analysis_task (LIKE public.fitness_analysis_task INCLUDING DEFAULTS)");
        db.execute("CREATE TEMP SEQUENCE test_task_id");
        db.execute("ALTER TABLE pg_temp.fitness_analysis_task ALTER COLUMN id SET DEFAULT nextval('pg_temp.test_task_id')");
    }
}
