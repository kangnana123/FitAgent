package com.fitagent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitagent.mapper.*;
import com.fitagent.service.fitness.FitnessAnalysisConsumer;
import com.fitagent.service.llm.LlmService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.*;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "fitagent.rate-limit.namespace=fitagent:test:${random.uuid}",
        "FITAGENT_MQ_TOPIC=FitnessVideoTestQueue",
        "FITAGENT_MQ_CONSUMER=FitnessVideoTestConsumer"
})
@AutoConfigureMockMvc
@EnabledIfSystemProperty(named = "fitness.integration", matches = "true")
class FitnessIntegrationTest {
    @org.springframework.beans.factory.annotation.Value("${POSTGRES_ADMIN_PASSWORD}")
    private String testAdminPassword;
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired MediaMapper media;
    @Autowired MinioMapper files;
    @Autowired FitnessAnalysisMapper tasks;
    @Autowired FitnessAnalysisConsumer consumer;
    @Autowired ObjectMapper json;
    @MockitoBean LlmService model;

    /** 使用真实视频服务、私有存储和数据库，固定模型输出以验证编排和下载隔离。 */
    @Test
    void manualStartAndDownload() throws Exception {
        var path = Path.of(System.getProperty("video.fixture"));
        String key = "videos/" + UUID.randomUUID();
        String api = "/api/fitness/analysis";
        String username = "fitness-test-" + UUID.randomUUID();
        long user = db.queryForObject("INSERT INTO app_user(username,password_hash) VALUES (?,?) RETURNING id",
                Long.class, username, "disabled");
        var counting = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        try (var input = Files.newInputStream(path)) {
            files.put(key, input, Files.size(path));
            long video = media.save(user, "sample.mp4", key, Files.size(path), "0".repeat(32)).id();
            assertThat(tasks.find(user, null, video)).isNull();
            when(model.vision(anyString(), anyList(), any())).thenReturn(json.readTree("{\"sets\":[]}"), json.readTree("""
                    {"sets":[{"exercise":"back_squat","name":"深蹲","start":0,"end":3,"view":"side"}]}
                    """)).thenAnswer(call -> {
                        counting.countDown();
                        release.await(30, TimeUnit.SECONDS);
                        return json.readTree("{\"repsSeen\":null}");
                    }).thenReturn(json.readTree("{\"summary\":\"测试\",\"moments\":[]}"),
                    json.readTree("{\"summary\":\"测试\",\"limitations\":\"未测量\"}"));
            String body = "{\"mediaId\":" + video + "}";
            mvc.perform(post(api).contentType("application/json").content(body)).andExpect(status().isUnauthorized());
            mvc.perform(post(api).sessionAttr("userId", user+1).contentType("application/json").content(body))
                    .andExpect(status().isNotFound());
            var empty = mvc.perform(post(api).sessionAttr("userId", user).contentType("application/json").content(body))
                    .andExpect(status().isAccepted()).andReturn().getResponse();
            long emptyId = json.readTree(empty.getContentAsByteArray()).path("taskId").asLong();
            await().atMost(30, TimeUnit.SECONDS).until(() -> tasks.find(user, emptyId, null).status().equals("FAILED"));
            assertThat(tasks.find(user, emptyId, null).errorMessage()).contains("未识别到训练动作");
            mvc.perform(get(api + "/" + emptyId + "/report").sessionAttr("userId", user)).andExpect(status().isConflict());
            var response = mvc.perform(post(api).sessionAttr("userId", user).contentType("application/json").content(body))
                    .andExpect(status().isAccepted()).andReturn().getResponse();
            long id = json.readTree(response.getContentAsByteArray()).path("taskId").asLong();
            mvc.perform(post(api).sessionAttr("userId", user).contentType("application/json").content(body))
                    .andExpect(jsonPath("$.taskId").value(id));
            assertThat(counting.await(30, TimeUnit.SECONDS)).isTrue();
            String action = api + "/" + id;
            mvc.perform(post(action + "/pause")).andExpect(status().isUnauthorized());
            mvc.perform(post(action + "/pause").sessionAttr("userId", user+1)).andExpect(status().isNotFound());
            mvc.perform(post(action + "/pause").sessionAttr("userId", user))
                    .andExpect(jsonPath("$.status").value("PAUSED"));
            mvc.perform(post(action + "/resume").sessionAttr("userId", user)).andExpect(status().isConflict());
            String discarded = "fitness/tmp/" + id + "/" + UUID.randomUUID() + ".jpg";
            files.put(discarded, new java.io.ByteArrayInputStream(new byte[]{1}), 1);
            release.countDown();
            await().until(() -> tasks.find(user, id, null).progress() == 70);
            var snapshot = json.readTree(tasks.checkpoint(id));
            assertThat(snapshot.path("nextNode").asText()).isEqualTo("MOTION_MEASURE");
            String frame = snapshot.at("/sheets/S1/0").asText();
            assertThat(files.exists(frame)).isTrue();
            await().until(() -> {
                consumer.cleanIdleTasks();
                return db.queryForObject("SELECT cleanup_at IS NULL FROM fitness_analysis_task WHERE id=?", Boolean.class, id);
            });
            assertThat(files.exists(frame)).isTrue();
            assertThat(files.exists(discarded)).isFalse();
            assertThat(json.readTree(tasks.checkpoint(id))).isEqualTo(snapshot);
            mvc.perform(post(action + "/resume").sessionAttr("userId", user+1)).andExpect(status().isNotFound());
            await().until(() -> mvc.perform(post(action + "/resume").sessionAttr("userId", user))
                    .andReturn().getResponse().getStatus() == 200);
            await().atMost(3, TimeUnit.MINUTES).until(() -> tasks.find(user, id, null).status().matches("SUCCESS|FAILED"));
            assertThat(tasks.find(user, id, null).errorMessage()).isNull();
            await().until(() -> !files.exists(frame));
            mvc.perform(get(api + "/latest").param("mediaId", String.valueOf(video)).sessionAttr("userId", user))
                    .andExpect(jsonPath("$.taskId").value(id)).andExpect(jsonPath("$.downloadable").value(true));
            String url = api + "/" + id + "/report";
            mvc.perform(get(url).sessionAttr("userId", user+1)).andExpect(status().isNotFound());
            mvc.perform(get(url).sessionAttr("userId", user)).andExpect(status().isOk())
                    .andExpect(content().string(org.hamcrest.Matchers.containsString("杠铃后蹲")));
        } finally {
            release.countDown();
            for (String report : db.queryForList("SELECT report_object_key FROM fitness_analysis_task WHERE user_id=? AND report_object_key IS NOT NULL", String.class, user)) {
                files.remove(report);
            }
            files.remove(key);
            db.update("DELETE FROM media_files WHERE user_id=?", user);
            // 应用账号无删除用户权限。仅清理本地集成测试新建的禁用账号。
            try (var local = db.getDataSource().getConnection();
                 var connection = java.sql.DriverManager.getConnection(
                    local.getMetaData().getURL(), "fitagent", testAdminPassword);
                 var delete = connection.prepareStatement("DELETE FROM app_user WHERE id=? AND username=? AND password_hash='disabled'")) {
                delete.setLong(1, user);
                delete.setString(2, username);
                delete.executeUpdate();
            }
        }
    }
}
