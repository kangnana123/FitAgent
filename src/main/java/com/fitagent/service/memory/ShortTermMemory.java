package com.fitagent.service.memory;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fitagent.config.MemoryConfig;
import com.fitagent.mapper.MemoryMapper;
import com.fitagent.mapper.RedisMemoryMapper;
import com.fitagent.model.ConversationMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class ShortTermMemory {
    private static final Logger log = LoggerFactory.getLogger(ShortTermMemory.class);
    private final MemoryMapper memoryMapper;
    private final RedisMemoryMapper redis;
    private final int limit;

    /** 注入归档和缓存组件，并将配置轮数换算为消息上限。 */
    public ShortTermMemory(MemoryMapper memoryMapper, RedisMemoryMapper redis, MemoryConfig config) {
        this.memoryMapper = memoryMapper;
        this.redis = redis;
        this.limit = config.maxTurns() * 2;
    }

    /** 串行归档消息并更新唯一的短期窗口。 */
    public synchronized List<ConversationMessage> add(String role, String content) {
        return window(memoryMapper.archive(role, content));
    }

    /** 读取窗口，避免与追加或回填交错。 */
    public synchronized List<ConversationMessage> getMessages() {
        return window(null);
    }

    /** 核对缓存与归档编号，缺失时回填，Redis 不可用时读取数据库。 */
    private List<ConversationMessage> window(ConversationMessage added) {
        // 只核对索引中的 ID，避免 Redis 恢复后继续使用断线前的旧窗口。
        var expected = memoryMapper.recentIds(limit);
        try {
            if (added != null) redis.write(limit, List.of(added), false);
            var cached = redis.read();
            if (cached.stream().map(ConversationMessage::id).toList().equals(expected)) return cached;
        } catch (JsonProcessingException e) {
            log.warn("短期记忆格式异常，重新加载");
        } catch (RuntimeException e) {
            log.warn("Redis 不可用，改用聊天归档");
            return memoryMapper.recent(limit);
        }

        var restored = memoryMapper.recent(limit);
        try {
            redis.write(limit, restored, true);
        } catch (JsonProcessingException | RuntimeException e) {
            log.warn("短期记忆回填失败，使用聊天归档");
        }
        return restored;
    }
}
