package com.fitagent.mapper;

import com.fitagent.config.AiRateLimitConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class RedisRateLimitMapper {
    private static final RedisScript<Long> ACQUIRE = RedisScript.of(
            new ClassPathResource("redis/ai-token-bucket.lua"), Long.class);
    private final StringRedisTemplate redis;
    private final String prefix;

    /** 复用现有 Redis，两个键通过相同的哈希标签落在同一个槽。 */
    public RedisRateLimitMapper(StringRedisTemplate redis,
                                @Value("${fitagent.rate-limit.namespace:fitagent}") String namespace) {
        this.redis = redis;
        this.prefix = namespace + ":limit:{ai}:";
    }

    /** 原子申请用户和全局令牌，返回 0 表示成功，正数为建议等待秒数。 */
    public Long acquire(long userId, AiRateLimitConfig config) {
        return redis.execute(ACQUIRE, List.of(prefix + "user:" + userId, prefix + "global"),
                String.valueOf(config.userCapacity()), String.valueOf(config.userPerMinute()),
                String.valueOf(config.globalCapacity()), String.valueOf(config.globalPerMinute()));
    }
}
