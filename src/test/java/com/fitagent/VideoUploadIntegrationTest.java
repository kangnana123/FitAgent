package com.fitagent;

import com.fitagent.mapper.MinioMapper;
import com.fitagent.service.media.ChunkUploadService;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockMultipartFile;
import java.io.ByteArrayOutputStream;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@EnabledIfSystemProperty(named = "video.integration", matches = "true")
class VideoUploadIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired MinioMapper objects;
    @Autowired ChunkUploadService uploads;
    @Autowired com.fitagent.mapper.RedisUploadMapper state;
    @Autowired StringRedisTemplate redis;
    private final List<String> sessions = new ArrayList<>();

    /** 回滚数据库时同步清除本次测试写入的 Redis 状态。 */
    @AfterEach
    void clearProgress() {
        for (String id : sessions) {
            String key = "upload:chunked:" + id;
            redis.delete(List.of(key, key + ":parts", key + ":completed"));
        }
    }
    private static final String API = "/api/media/";
    private static final int PART = 5 * 1024 * 1024;
    private long user;

    /** 在回滚事务内创建独立测试用户。 */
    @BeforeEach
    void setup() {
        user = db.queryForObject("INSERT INTO app_user(username,password_hash) VALUES (?,?) RETURNING id",
                Long.class, UUID.randomUUID().toString(), "disabled");
    }

    /** 计算与浏览器一致的分片指纹并创建会话。 */
    private String init(byte[]... parts) throws Exception {
        var manifest = MessageDigest.getInstance("SHA-256");
        int size = 0;
        for (var part : parts) {
            manifest.update(MessageDigest.getInstance("SHA-256").digest(part));
            size += part.length;
        }
        String id = mvc.perform(post(API + "init-upload").sessionAttr("userId", user)
                .param("filename", "test.mp4").param("size", "" + size).param("totalChunks", "" + parts.length)
                .param("fingerprint", HexFormat.of().formatHex(manifest.digest())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        sessions.add(id);
        return id;
    }

    /** 发送一个分片并验证状态码。 */
    private void part(String id, int index, int count, byte[] bytes, int statusCode) throws Exception {
        mvc.perform(multipart(API + "upload-chunk").file("file", bytes).sessionAttr("userId", user)
                .param("uploadId", id).param("chunkIndex", "" + index).param("totalChunks", "" + count))
                .andExpect(status().is(statusCode));
    }

    /** 验证真实视频的断点续传、重复分片、跨账号隔离和幂等合并。 */
    @Test
    void resume() throws Exception {
        byte[] video = Files.readAllBytes(Path.of(System.getProperty("video.fixture")));
        assertThat(video.length).isBetween(PART + 1, PART * 2);
        byte[] first = Arrays.copyOf(video, PART);
        byte[] last = Arrays.copyOfRange(video, PART, video.length);
        String id = init(first, last);
        try {
            part(id, 0, 2, first, 200);
            part(id, 0, 2, first, 200);
            part(id, 0, 2, new byte[PART], 409);
            var complete = post(API + "complete-upload").param("uploadId", id);
            mvc.perform(complete).andExpect(status().isUnauthorized());
            mvc.perform(complete.sessionAttr("userId", user + 1)).andExpect(status().isForbidden());
            mvc.perform(complete.sessionAttr("userId", user)).andExpect(status().isConflict());
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(MessageDigest.getInstance("SHA-256").digest(first));
            digest.update(MessageDigest.getInstance("SHA-256").digest(last));
            mvc.perform(get(API + "upload-status").sessionAttr("userId", user).param("uploadId", id)
                    .param("fingerprint", HexFormat.of().formatHex(digest.digest())))
                    .andExpect(status().isOk()).andExpect(content().string("[0]"));
            part(id, 1, 2, last, 200);
            var reader = state.lock(id).readLock();
            reader.lock();
            try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                try {
                    var blocked = executor.submit(() -> mvc.perform(post(API + "complete-upload")
                            .sessionAttr("userId", user).param("uploadId", id)).andReturn().getResponse().getStatus());
                    assertThat(blocked.get(5, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(409);
                } finally {
                    reader.unlock();
                }
            }
            String result = mvc.perform(complete).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            mvc.perform(complete).andExpect(content().string(result));
            assertThat(db.queryForObject("SELECT count(*) FROM media_files WHERE user_id=?", Integer.class, user)).isOne();
            var out = new ByteArrayOutputStream();
            objects.copyObjectTo("videos/" + id, out);
            assertThat(Arrays.equals(out.toByteArray(), video)).isTrue();
        } finally {
            objects.remove("videos/" + id);
            objects.remove("chunk-uploads/" + id + "/part-0");
            objects.remove("chunk-uploads/" + id + "/part-1");
        }
    }

    /** 验证伪视频被拒绝，放弃后不能再续传。 */
    @Test
    void invalidVideo() throws Exception {
        byte[] bytes = {1, 2, 3};
        String id = init(bytes);
        try {
            part(id, 0, 1, bytes, 200);
            mvc.perform(post(API + "complete-upload").sessionAttr("userId", user).param("uploadId", id))
                    .andExpect(status().isBadRequest());
            mvc.perform(delete(API + "upload-session").sessionAttr("userId", user).param("uploadId", id))
                    .andExpect(status().isOk());
            part(id, 0, 1, bytes, 410);
        } finally {
            objects.remove("chunk-uploads/" + id + "/part-0");
        }
    }

    /** 在受限 JVM 堆上分片读取真实大视频，模拟中断后继续并验证完整对象。 */
    @Test
    @EnabledIfSystemProperty(named = "video.large", matches = ".+")
    void largeVideo() throws Exception {
        Path file = Path.of(System.getProperty("video.large"));
        long size = Files.size(file);
        assertThat(size).isGreaterThanOrEqualTo(1L << 30);
        int count = (int) ((size + PART - 1) / PART);
        var manifest = MessageDigest.getInstance("SHA-256");
        var expected = MessageDigest.getInstance("MD5");
        try (var input = Files.newInputStream(file)) {
            for (int i = 0; i < count; i++) {
                byte[] part = input.readNBytes(PART);
                expected.update(part);
                manifest.update(MessageDigest.getInstance("SHA-256").digest(part));
            }
        }
        String fingerprint = HexFormat.of().formatHex(manifest.digest());
        String id = uploads.initialize("large.mp4", count, user, size, fingerprint);
        sessions.add(id);
        try (var input = Files.newInputStream(file)) {
            for (int i = 0; i < count; i++) {
                if (i == count / 2) {
                    uploads.verifyFile(id, user, fingerprint);
                    assertThat(uploads.uploadedChunks(id, user)).hasSize(i);
                }
                uploads.uploadChunk(id, i, count, new MockMultipartFile("file", input.readNBytes(PART)), user);
            }
            var result = uploads.complete(id, user);
            assertThat(result.sizeBytes()).isEqualTo(size);
            assertThat(result.md5()).isEqualTo(HexFormat.of().formatHex(expected.digest()));
            var actual = MessageDigest.getInstance("MD5");
            objects.copyObjectTo("videos/" + id,
                    new java.security.DigestOutputStream(java.io.OutputStream.nullOutputStream(), actual));
            assertThat(HexFormat.of().formatHex(actual.digest())).isEqualTo(result.md5());
        } finally {
            objects.remove("videos/" + id);
            for (int i = 0; i < count; i++) objects.remove("chunk-uploads/" + id + "/part-" + i);
        }
    }
}
