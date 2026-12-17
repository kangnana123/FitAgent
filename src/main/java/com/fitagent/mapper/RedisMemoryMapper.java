package com.fitagent.mapper;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitagent.model.ConversationMessage;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Component
public class RedisMemoryMapper {
    private static final DefaultRedisScript<Long> WRITE = new DefaultRedisScript<>("""
            if ARGV[1] == 'replace' then redis.call('DEL', KEYS[1]) end
            for i = 3, #ARGV do redis.call('RPUSH', KEYS[1], ARGV[i]) end
            redis.call('LTRIM', KEYS[1], -tonumber(ARGV[2]), -1)
            return redis.call('LLEN', KEYS[1])
            """, Long.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper json;

    /** 注入 Redis 客户端和消息序列化器。 */
    public RedisMemoryMapper(StringRedisTemplate redis, ObjectMapper json) {
        this.redis = redis;
        this.json = json;
    }

    /** 构造当前账号专属的短期记忆键。 */
    private String key(long user) {
        return "fitagent:memory:short:{" + user + "}";
    }

    /** 按写入顺序读取并反序列化 Redis 消息列表。 */
    public List<ConversationMessage> read(long user) throws JsonProcessingException {
        List<ConversationMessage> result = new ArrayList<>();
        for (String entry : redis.opsForList().range(key(user), 0, -1)) {
            result.add(json.readValue(entry, ConversationMessage.class));
        }
        return result;
    }

    /** 用 Lua 原子追加或重建窗口，并裁剪到指定消息数。 */
    public void write(long user, int limit, List<ConversationMessage> messages, boolean replace)
            throws JsonProcessingException {
        List<String> args = new ArrayList<>();
        args.add(replace ? "replace" : "append");
        args.add(String.valueOf(limit));
        for (var message : messages) args.add(json.writeValueAsString(message));
        redis.execute(WRITE, List.of(key(user)), args.toArray());
    }
}
