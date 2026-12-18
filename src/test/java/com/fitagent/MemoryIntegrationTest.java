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

    /** 验证连续整理及从数据库恢复后都不会重复扣减同一段时间。 */
    @Test
    void persistsIncrementalDecay() {
        var item = new com.fitagent.model.MemoryItem(0, "场馆", .5, null);
        item.setCreatedAt(java.time.LocalDateTime.now().minusDays(30));
        item.setId(memoryMapper.insert(item));
        for (int i = 0; i < 4; i++) {
            var memory = new com.fitagent.service.memory.LongTermMemory();
            memory.setConsolidationConfig(config);
            memoryMapper.load().forEach(memory::storeItem);
            memory.consolidate();
            memoryMapper.saveConsolidation(List.of(), memory.getItems());
        }
        var restored = memoryMapper.load().getFirst();
        assertThat(restored.getImportance()).isEqualTo(.5 * Math.pow(config.decayRate(), 30));
        assertThat(restored.getLastDecayedAt()).isEqualTo(restored.getCreatedAt().plusDays(30));
    }

    /** 验证场馆规则和工具失败记录均可进入聊天上下文。 */
    @Test
    void recallsPoliciesAndToolFailures() {
        var state = new MemoryService(history, memoryMapper, config);
        state.store("场馆周一闭馆", .8, null, "policy", List.of());
        state.store("预约接口超时", .6, null, "tool_failure", List.of());
        assertThat(state.recall("场馆周一闭馆", null)).contains("场馆周一闭馆");
        assertThat(state.recall("预约接口超时", null)).contains("预约接口超时");
    }

    /** 验证偏好覆盖、长期记忆恢复和去重。 */
    @Test
    void restoresProfileAndLongTermItems() {
        var state = new MemoryService(history, memoryMapper, config);
        state.savePreferences(Map.of("运动偏好", "跑步"));
        state.savePreferences(Map.of("运动偏好", "羽毛球"));
        state.store("场馆周一闭馆", .5, null, "general", List.of("场馆"));
        state.store("场馆周一闭馆", .8, null, "general", List.of("开放时间"));
        var restored = new MemoryService(history, memoryMapper, config);
        assertThat(restored.profile().getData()).containsEntry("运动偏好", "羽毛球");
        assertThat(restored.items()).hasSize(1);
        assertThat(restored.recall("场馆周一闭馆", null)).hasSize(1);
        assertThat(restored.items().getFirst().getTags()).contains("开放时间");
    }
}
