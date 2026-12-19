package com.fitagent.service.fitness;

import com.fitagent.mapper.FitnessAnalysisMapper;
import com.fitagent.mapper.MediaMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = {
        "fitagent.rate-limit.namespace=fitagent:test:${random.uuid}",
        "FITAGENT_MQ_TOPIC=FitnessTestQueue",
        "FITAGENT_MQ_CONSUMER=FitnessTestConsumerQueue"
})
@EnabledIfSystemProperty(named = "fitness.mq.integration", matches = "true")
class FitnessMqIntegrationTest {
    @org.springframework.beans.factory.annotation.Value("${POSTGRES_ADMIN_PASSWORD}") String adminPassword;
    @Autowired FitnessAnalysisService analysis;
    @Autowired FitnessAnalysisMapper tasks;
    @Autowired FitnessAnalysisProducer producer;
    @Autowired JdbcTemplate db;
    @Autowired MediaMapper media;
    @MockitoBean FitnessWorkflow workflow;

    /** 真实 MQ 投递和重试，模拟耗时工作流，不调用模型。 */
    @Test
    void retryAndReuse() throws Exception {
        String key = UUID.randomUUID().toString();
        long user = createUser(key);
        long other = createUser(key + "-2");
        try {
            String hash = key.replace("-", "");
            long first = media.save(user, "a.mp4", key, 10, hash).id();
            long second = media.save(user, "b.mp4", key + "-2", 10, hash).id();
            doThrow(new FitnessWorkflow.Failure("临时失败", false)).doAnswer(call -> {
                long id = call.getArgument(0);
                tasks.finish(id, "{}", FitnessWorkflow.reportKey(id));
                return null;
            }).when(workflow).run(anyLong(), eq(key));
            long id = analysis.start(user, first).taskId();
            assertThat(analysis.start(user, second).taskId()).isEqualTo(id);
            await().atMost(Duration.ofSeconds(90)).until(() -> analysis.get(user, id).downloadable());
            assertThat(analysis.latest(user, second).taskId()).isEqualTo(id);
            assertThat(analysis.start(user, second).taskId()).isEqualTo(id);
            producer.send(id);
            verify(workflow, after(1500).times(2)).run(id, key);
            long third = media.save(other, "c.mp4", key + "-3", 10, hash).id();
            assertThat(analysis.latest(other, third)).isNull();
            assertThat(tasks.find(other, id, null)).isNull();
            assertThat(tasks.submit(other, third).id()).isNotEqualTo(id);
        } finally {
            cleanup(other, key + "-2");
            cleanup(user, key);
        }
    }

    /** 暂停时允许收尾，继续必须等待原消费者释放锁，且复用原任务。 */
    @Test
    void pauseAndResume() throws Exception {
        String key = UUID.randomUUID().toString();
        long user = createUser(key);
        var running = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        try {
            long video = media.save(user, "pause.mp4", key, 10, key.replace("-", "")).id();
            doAnswer(call -> {
                long id = call.getArgument(0);
                running.countDown();
                release.await(20, java.util.concurrent.TimeUnit.SECONDS);
                tasks.saveCheckpoint(id, "{\"nextNode\":\"COUNT\"}", 45);
                return null;
            }).doAnswer(call -> {
                long id = call.getArgument(0);
                tasks.finish(id, "{}", FitnessWorkflow.reportKey(id));
                return null;
            }).when(workflow).run(anyLong(), eq(key));
            long id = analysis.start(user, video).taskId();
            assertThat(running.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(tasks.pause(user+1, id)).isFalse();
            assertThat(analysis.pause(user, id).status()).isEqualTo("PAUSED");
            assertThat(analysis.start(user, video).taskId()).isEqualTo(id);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> analysis.resume(user, id, false))
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                    .hasMessageContaining("409");
            release.countDown();
            await().until(() -> analysis.get(user, id).progress() == 45);
            assertThat(tasks.checkpoint(id)).contains("COUNT");
            await().ignoreExceptions().until(() -> analysis.resume(user, id, false).taskId() == id);
            await().until(() -> analysis.get(user, id).downloadable());
            assertThat(tasks.checkpoint(id)).isNull();
            assertThat(attempts(id)).isZero();
            verify(workflow, times(2)).run(id, key);
        } finally {
            release.countDown();
            cleanup(user, key);
        }
    }

    /** 模拟停机遗留状态，验证重新排队、暂停保留和耗尽后的手动重试。 */
    @Test
    void recoverInterruptedTasks() throws Exception {
        String key = UUID.randomUUID().toString();
        long user = createUser(key);
        try {
            long first = media.save(user, "a.mp4", key, 10, key.replace("-", "")).id();
            long second = media.save(user, "b.mp4", key + "-2", 10, UUID.randomUUID().toString().replace("-", "")).id();
            long running = tasks.submit(user, first).id();
            long paused = tasks.submit(user, second).id();
            tasks.claim(running);
            tasks.claim(paused);
            tasks.pause(user, paused);
            tasks.saveCheckpoint(running, "{\"nextNode\":\"COUNT\"}", 45);
            assertThat(tasks.recover()).contains(running).doesNotContain(paused);
            assertThat(analysis.get(user, paused).status()).isEqualTo("PAUSED");
            assertThat(tasks.claim(running).attempt()).isEqualTo(1);
            assertThat(tasks.retry(running)).isTrue();
            assertThat(tasks.claim(running).attempt()).isEqualTo(2);
            assertThat(tasks.retry(running)).isTrue();
            assertThat(tasks.claim(running).attempt()).isEqualTo(3);
            assertThat(tasks.fail(running, "超时", false)).isTrue();
            assertThat(attempts(running)).isEqualTo(3);
            assertThat(analysis.get(user, running).canRetry()).isTrue();
            assertThat(tasks.dueForCleanup()).contains(running);
            assertThat(tasks.beginCleanup(running)).isTrue();
            assertThat(tasks.beginCleanup(running)).isFalse();
            tasks.cleaned(running);
            assertThat(tasks.checkpoint(running)).contains("COUNT");
            doAnswer(call -> {
                tasks.finish(running, "{}", FitnessWorkflow.reportKey(running));
                return null;
            }).when(workflow).run(running, key);
            analysis.resume(user, running, true);
            await().until(() -> analysis.get(user, running).downloadable());
            assertThat(attempts(running)).isZero();
            verify(workflow).run(running, key);
        } finally {
            cleanup(user, key);
        }
    }

    /** 已领取后写回失败，直接重投消息应恢复 RUNNING，不能唤醒暂停或成功的任务。 */
    @Test
    void redeliverRunning() throws Exception {
        String key = UUID.randomUUID().toString();
        long user = createUser(key);
        try {
            long video = media.save(user, "lost.mp4", key, 10, key.replace("-", "")).id();
            long id = tasks.submit(user, video).id();
            tasks.claim(id);
            tasks.pause(user, id);
            assertThat(tasks.claim(id)).isNull();
            assertThat(tasks.enqueue(user, id, false)).isTrue();
            assertThat(tasks.beginCleanup(id)).isFalse();
            tasks.claim(id);
            assertThat(tasks.beginCleanup(id)).isFalse();
            tasks.saveCheckpoint(id, "{\"nextNode\":\"REVIEW\"}", 85);
            doAnswer(call -> {
                assertThat(tasks.checkpoint(id)).contains("REVIEW");
                assertThat(tasks.finish(id, "{}", FitnessWorkflow.reportKey(id))).isTrue();
                return null;
            }).when(workflow).run(id, key);
            producer.send(id);
            await().atMost(Duration.ofSeconds(30)).until(() -> analysis.get(user, id).downloadable());
            assertThat(tasks.claim(id)).isNull();
            assertThat(tasks.finish(id, "{}", "other")).isFalse();
            assertThat(attempts(id)).isZero();
            verify(workflow).run(id, key);
        } finally {
            cleanup(user, key);
        }
    }

    /** 投递失败可手动重试，但不虚增分析次数，永久失败则拒绝重试。 */
    @Test
    void sendFailureIsNotAnAnalysisAttempt() throws Exception {
        String key = UUID.randomUUID().toString();
        long user = createUser(key);
        try {
            long video = media.save(user, "unsent.mp4", key, 10, key.replace("-", "")).id();
            long id = tasks.submit(user, video).id();
            tasks.sendFailed(id, true);
            assertThat(attempts(id)).isZero();
            assertThat(analysis.get(user, id).canRetry()).isTrue();
            assertThat(tasks.enqueue(user, id, true)).isTrue();
            tasks.claim(id);
            assertThat(tasks.retry(id)).isTrue();
            tasks.sendFailed(id, true);
            assertThat(analysis.get(user, id).status()).isEqualTo("PENDING");
            tasks.sendFailed(id, false);
            assertThat(analysis.get(user, id).canRetry()).isTrue();
            assertThat(attempts(id)).isEqualTo(1);
            assertThat(tasks.enqueue(user, id, true)).isTrue();
            tasks.claim(id);
            assertThat(tasks.fail(id, "损坏", true)).isTrue();
            assertThat(analysis.get(user, id).canRetry()).isFalse();
            assertThat(tasks.enqueue(user, id, true)).isFalse();
        } finally {
            cleanup(user, key);
        }
    }

    /** 查询实际持久化的失败次数。 */
    private int attempts(long id) {
        return db.queryForObject("SELECT attempts FROM fitness_analysis_task WHERE id=?", Integer.class, id);
    }

    /** 独立临时表模拟旧版领取计数，两次执行迁移只减去正在执行的那一次。 */
    @Test
    void migrateAttemptsOnce() throws Exception {
        try (var connection = db.getDataSource().getConnection()) {
            connection.setAutoCommit(false);
            try (var sql = connection.createStatement()) {
                sql.execute("CREATE TEMP TABLE fitness_analysis_task (LIKE fitness_analysis_task)");
                sql.execute("CREATE TEMP TABLE media_files (LIKE media_files)");
                sql.execute("SET LOCAL search_path TO pg_temp");
                sql.execute("ALTER TABLE fitness_analysis_task DROP COLUMN checkpoint_json");
                sql.execute("ALTER TABLE fitness_analysis_task DROP COLUMN cleanup_at");
                sql.execute("""
                        INSERT INTO fitness_analysis_task
                            (id,user_id,media_id,status,attempts,current_stage,stage_name,progress,created_at,updated_at)
                        SELECT n,1,n,s,a,'COUNT','计次',45,now(),now()
                        FROM (VALUES (1,'RUNNING',2),(2,'PENDING',2),(3,'FAILED',3),(4,'RUNNING',0)) v(n,s,a)
                        """);
                var script = new org.springframework.core.io.ClassPathResource("migrations/fitness.sql");
                for (int pass = 0; pass < 2; pass++) {
                    org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(connection, script);
                    try (var rows = sql.executeQuery("SELECT string_agg(attempts::text,',' ORDER BY id) FROM fitness_analysis_task")) {
                        assertThat(rows.next()).isTrue();
                        assertThat(rows.getString(1)).isEqualTo("1,2,3,0");
                    }
                }
            } finally {
                connection.rollback();
            }
        }
    }

    /** 建立独立测试用户。 */
    private long createUser(String key) {
        return db.queryForObject("INSERT INTO app_user(username,password_hash) VALUES (?,?) RETURNING id",
                Long.class, key, "disabled");
    }

    /** 仅清理本次创建的测试数据。 */
    private void cleanup(long user, String key) throws Exception {
        db.update("DELETE FROM media_files WHERE user_id=?", user);
        try (var local = db.getDataSource().getConnection();
             var connection = java.sql.DriverManager.getConnection(
                local.getMetaData().getURL(), "fitagent", adminPassword);
             var delete = connection.prepareStatement("DELETE FROM app_user WHERE id=? AND username=? AND password_hash='disabled'")) {
            delete.setLong(1, user);
            delete.setString(2, key);
            delete.executeUpdate();
        }
    }
}
