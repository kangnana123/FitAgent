package com.fitagent;

import com.fitagent.config.MemoryConfig;
import com.fitagent.mapper.MemoryMapper;
import com.fitagent.service.memory.ShortTermMemory;
import com.fitagent.service.memory.UserMemoryManager;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Transactional
@EnabledIfSystemProperty(named = "memory.integration", matches = "true")
class MemoryIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired MemoryConfig config;
    @Autowired MemoryMapper memoryMapper;
    @Autowired StringRedisTemplate redis;
    @Autowired ShortTermMemory history;
    @Autowired UserMemoryManager users;
    private long user;
    private String key;

    /** 创建仅在当前事务中存在的测试用户。 */
    private long createUser() {
        return db.queryForObject("INSERT INTO app_user(username,password_hash) VALUES (?,?) RETURNING id",
                Long.class, UUID.randomUUID().toString(), "disabled");
    }

    /** 准备用户和对应的 Redis 键。 */
    @BeforeEach
    void prepare() {
        user = createUser();
        key = "fitagent:memory:short:{" + user + "}";
    }

    /** 删除当前测试写入的 Redis 窗口。 */
    @AfterEach
    void clearRedis() {
        redis.delete(key);
    }

    /** 验证完整归档、窗口裁剪及缓存缺失和过时后的回填。 */
    @Test
    void archivesFullHistoryAndRepairsMissingAndStaleWindows() {
        int limit = config.maxTurns() * 2;
        for (int i = 0; i < limit + 2; i++) {
            history.add(user, i % 2 == 0 ? "user" : "assistant", "消息" + i);
        }
        assertThat(redis.opsForList().size(key)).isEqualTo((long) limit);
        assertThat(redis.getExpire(key)).isEqualTo(-1L);
        assertThat(memoryMapper.recent(user, limit + 2)).hasSize(limit + 2);
        redis.delete(key);
        assertThat(history.getMessages(user).getFirst().content()).isEqualTo("消息2");
        assertThat(redis.opsForList().size(key)).isEqualTo((long) limit);
        memoryMapper.archive(user, "user", "离线消息");
        assertThat(history.getMessages(user).getLast().content()).isEqualTo("离线消息");
        assertThat(redis.opsForList().index(key, -1)).contains("离线消息");
        assertThat(memoryMapper.recent(createUser(), limit)).isEmpty();
    }

    /** 验证偏好覆盖、长期记忆恢复和账号隔离。 */
    @Test
    void restoresOnlyTheOwnersProfileAndLongTermItems() {
        var state = users.forUser(user);
        state.savePreferences(Map.of("运动偏好", "跑步"));
        state.savePreferences(Map.of("运动偏好", "羽毛球"));
        state.store("场馆周一闭馆", .5, null, "general", List.of("场馆"), null);
        state.store("场馆周一闭馆", .8, null, "general", List.of("开放时间"), null);
        var restored = new UserMemoryManager(memoryMapper, config).forUser(user);
        assertThat(restored.profile().getData()).containsEntry("运动偏好", "羽毛球");
        assertThat(restored.items()).hasSize(1);
        assertThat(restored.recall("场馆周一闭馆", null)).hasSize(1);
        assertThat(restored.items().getFirst().getTags()).contains("开放时间");
        var other = users.forUser(createUser());
        assertThat(other.profile().getData()).isEmpty();
        assertThat(other.items()).isEmpty();
    }
}
