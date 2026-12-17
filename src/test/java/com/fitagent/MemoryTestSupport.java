package com.fitagent;

import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;

import java.util.UUID;

/** 使用事务内的临时表和专属 Redis 键，避免测试读写日常聊天记录。 */
@Sql(statements = {
        "CREATE TEMP TABLE chat_history (LIKE public.chat_history INCLUDING ALL) ON COMMIT DROP",
        "CREATE TEMP TABLE preferences (LIKE public.preferences INCLUDING ALL) ON COMMIT DROP",
        "CREATE TEMP TABLE long_term_memory (LIKE public.long_term_memory INCLUDING ALL) ON COMMIT DROP"
})
public abstract class MemoryTestSupport {
    protected static final String KEY = "fitagent:test:short:" + UUID.randomUUID();
    @Autowired protected StringRedisTemplate redis;

    /** 让 Spring 使用本次测试独有的短期记忆键。 */
    @DynamicPropertySource
    static void isolateRedis(DynamicPropertyRegistry properties) {
        properties.add("fitagent.memory.redis-key", () -> KEY);
    }

    /** 只清理测试窗口。 */
    @AfterEach
    protected void clearWindow() {
        redis.delete(KEY);
    }
}
