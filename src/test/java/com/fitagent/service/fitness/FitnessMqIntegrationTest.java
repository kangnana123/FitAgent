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
