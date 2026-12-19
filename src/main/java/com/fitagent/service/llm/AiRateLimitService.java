package com.fitagent.service.llm;

import com.fitagent.config.AiRateLimitConfig;
import com.fitagent.mapper.RedisRateLimitMapper;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

@Service
public class AiRateLimitService {
    private final RedisRateLimitMapper buckets;
    private final AiRateLimitConfig config;

    /** 注入聊天和视频分析共用的令牌桶及规则。 */
    public AiRateLimitService(RedisRateLimitMapper buckets, AiRateLimitConfig config) {
        this.buckets = buckets;
        this.config = config;
    }

    /** 每次业务请求只申请一次，Redis 无法确认扣减时拒绝放行。 */
    public void requireQuota(long userId) {
        Long wait;
        try {
            wait = buckets.acquire(userId, config);
        } catch (DataAccessException failure) {
            throw new Unavailable(failure);
        }
        if (wait == null || wait < 0) throw new Unavailable(null);
        if (wait > 0) throw new RateLimited(wait);
    }

    public static final class RateLimited extends RuntimeException {
        public final long retryAfterSeconds;

        /** 保留两个桶都能恢复一次请求所需的等待时间。 */
        RateLimited(long retryAfterSeconds) {
            super("AI 请求过于频繁，请在 " + retryAfterSeconds + " 秒后重试");
            this.retryAfterSeconds = retryAfterSeconds;
        }
    }

    public static final class Unavailable extends RuntimeException {
        /** 保留内部原因，响应中仅返回通用提示。 */
        Unavailable(Throwable cause) {
            super("AI 请求限流服务暂不可用，请稍后重试", cause);
        }
    }
}
