package com.fitagent.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public record MemoryConfig(
        @Value("${FITAGENT_MEMORY_SHORT_TERM_MAX_TURNS}") int maxTurns,
        @Value("${FITAGENT_MEMORY_LONG_TERM_TOP_K}") int topK,
        @Value("${FITAGENT_MEMORY_SIMILARITY_THRESHOLD}") double similarityThreshold,
        @Value("${FITAGENT_MEMORY_DEDUP_THRESHOLD}") double dedupThreshold,
        @Value("${FITAGENT_MEMORY_TTL_DAYS}") int ttlDays,
        @Value("${FITAGENT_MEMORY_DECAY_RATE}") double decayRate,
        @Value("${FITAGENT_MEMORY_MIN_IMPORTANCE}") double minImportance,
        @Value("${FITAGENT_MEMORY_TRIGGER_INTERVAL}") int triggerInterval) {
    /** 校验短期记忆轮数与长期召回上限。 */
    public MemoryConfig {
        if (maxTurns <= 0 || topK <= 0) throw new IllegalArgumentException("记忆窗口和召回数量必须为正数");
    }
}
