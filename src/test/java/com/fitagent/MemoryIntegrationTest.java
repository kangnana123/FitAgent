package com.fitagent;

import com.fitagent.config.MemoryConfig;
import com.fitagent.mapper.MemoryMapper;
import com.fitagent.service.memory.ShortTermMemory;
import com.fitagent.service.memory.MemoryService;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Transactional
@EnabledIfSystemProperty(named = "memory.integration", matches = "true")
class MemoryIntegrationTest extends MemoryTestSupport {
    @Autowired MemoryConfig config;
    @Autowired MemoryMapper memoryMapper;
    @Autowired ShortTermMemory history;
    /** 验证完整归档、窗口裁剪及缓存缺失和过时后的回填。 */
    @Test
    void archivesFullHistoryAndRepairsMissingAndStaleWindows() {
        int limit = config.maxTurns() * 2;
        for (int i = 0; i < limit + 2; i++) {
            history.add(i % 2 == 0 ? "user" : "assistant", "消息" + i);
        }
        assertThat(redis.opsForList().size(KEY)).isEqualTo((long) limit);
        assertThat(redis.getExpire(KEY)).isEqualTo(-1L);
        assertThat(memoryMapper.recent(limit + 2)).hasSize(limit + 2);
        redis.delete(KEY);
        assertThat(history.getMessages().getFirst().content()).isEqualTo("消息2");
        assertThat(redis.opsForList().size(KEY)).isEqualTo((long) limit);
        memoryMapper.archive("user", "离线消息");
        assertThat(history.getMessages().getLast().content()).isEqualTo("离线消息");
        assertThat(redis.opsForList().index(KEY, -1)).contains("离线消息");

    }

    /** 验证偏好覆盖、长期记忆恢复和去重。 */
    @Test
    void restoresProfileAndLongTermItems() {
        var state = new MemoryService(history, memoryMapper, config);
        state.savePreferences(Map.of("运动偏好", "跑步"));
        state.savePreferences(Map.of("运动偏好", "羽毛球"));
        state.store("场馆周一闭馆", .5, null, "general", List.of("场馆"), null);
        state.store("场馆周一闭馆", .8, null, "general", List.of("开放时间"), null);
        var restored = new MemoryService(history, memoryMapper, config);
        assertThat(restored.profile().getData()).containsEntry("运动偏好", "羽毛球");
        assertThat(restored.items()).hasSize(1);
        assertThat(restored.recall("场馆周一闭馆", null)).hasSize(1);
        assertThat(restored.items().getFirst().getTags()).contains("开放时间");
    }
}
