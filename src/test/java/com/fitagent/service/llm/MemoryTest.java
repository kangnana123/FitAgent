package com.fitagent.service.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitagent.config.MemoryConfig;
import com.fitagent.model.MemoryItem;
import com.fitagent.service.memory.LongTermMemory;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class MemoryTest {
    private final LongTermMemory memory = new LongTermMemory();

    /** 初始化测试使用的长期记忆整理参数。 */
    MemoryTest() {
        memory.setConsolidationConfig(new MemoryConfig(5, 3, .8, .95, 30, .995, .3, 5));
    }

    /** 验证仅采纳有原文证据且长期有效的偏好。 */
    @Test
    void acceptsOnlySupportedPersistentPreferences() throws Exception {
        var items = new ObjectMapper().readTree("""
                [{"action":"new","key":"运动偏好","value":"羽毛球","evidence":"我喜欢羽毛球"},
                 {"action":"new","key":"语言","value":"英文","evidence":"这次用英文"},
                 {"action":"new","key":"姓名","value":"小康","evidence":"我叫小康"}]
                """);
        assertThat(LlmService.validatePreferences(items, "我喜欢羽毛球，这次用英文", Set.of()))
                .isEqualTo(Map.of("运动偏好", "羽毛球"));
    }

    /** 验证无向量时的文本去重和评分。 */
    @Test
    void scoresAndDeduplicatesWithoutEmbedding() {
        assertThat(memory.store("球场", .5, null)).isTrue();
        assertThat(memory.store("球场", .8, null)).isFalse();
        assertThat(memory.recall("球场", 3, null)).hasSize(1);
        assertThat(memory.getItems().getFirst().getScore()).isCloseTo(.94, org.assertj.core.data.Offset.offset(.0001));
        assertThat(memory.recall("游泳", 3, null)).isEmpty();
    }

    /** 验证向量合并后主键及分类标签正确保留。 */
    @Test
    void mergesSimilarVectorsAndRetainsDatabaseIdentity() {
        memory.storeClassified("A", .5, List.of(1., 0.), "general", List.of("a"), null);
        memory.syncLastItemPGID(11);
        memory.storeClassified("B", .8, List.of(.9, .4359), "policy", List.of("b"), "Constraints");
        memory.syncLastItemPGID(12);
        assertThat(memory.consolidate().deleteFromDB).containsExactly(12L);
        var merged = memory.getItems().getFirst();
        assertThat(merged.getId()).isEqualTo(11L);
        assertThat(merged.getTags()).containsExactlyInAnyOrder("a", "b");
        assertThat(merged.getCategory()).isEqualTo("policy");
    }

    /** 验证仅清理长期未访问且重要性低的记忆。 */
    @Test
    void expiresOnlyStaleLowImportanceItems() {
        MemoryItem old = new MemoryItem(1, "甲", .1, null);
        old.setLastAccessed(LocalDateTime.now().minusDays(40));
        memory.storeItem(old);
        memory.storeItem(new MemoryItem(2, "乙", .1, null));
        assertThat(memory.consolidate().deleteFromDB).containsExactly(1L);
    }
}
