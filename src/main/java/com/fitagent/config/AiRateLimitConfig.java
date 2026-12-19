package com.fitagent.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public record AiRateLimitConfig(
        @Value("${FITAGENT_AI_RATE_LIMIT_USER_CAPACITY}") int userCapacity,
        @Value("${FITAGENT_AI_RATE_LIMIT_USER_PER_MINUTE}") int userPerMinute,
        @Value("${FITAGENT_AI_RATE_LIMIT_GLOBAL_CAPACITY}") int globalCapacity,
        @Value("${FITAGENT_AI_RATE_LIMIT_GLOBAL_PER_MINUTE}") int globalPerMinute) {
    /** 启动时拒绝无效的桶容量和补充速率。 */
    public AiRateLimitConfig {
        if (userCapacity <= 0 || userPerMinute <= 0 || globalCapacity <= 0 || globalPerMinute <= 0) {
            throw new IllegalArgumentException("AI 令牌桶容量和每分钟补充量必须为正整数");
        }
    }
}
