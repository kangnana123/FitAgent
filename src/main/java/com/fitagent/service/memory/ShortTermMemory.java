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
import java.util.stream.Stream;

@Service
public class ShortTermMemory {
    private static final Logger log = LoggerFactory.getLogger(ShortTermMemory.class);
    private final Object[] locks = Stream.generate(Object::new).limit(256).toArray();
    private final MemoryMapper memoryMapper;
    private final RedisMemoryMapper redis;
    private final int limit;

    /** 注入归档和缓存组件，并将配置轮数换算为消息上限。 */
    public ShortTermMemory(MemoryMapper memoryMapper, RedisMemoryMapper redis, MemoryConfig config) {
        this.memoryMapper = memoryMapper;
        this.redis = redis;
        this.limit = config.maxTurns() * 2;
    }

    /** 在同一账号的锁内归档消息并返回更新后的窗口。 */
    public List<ConversationMessage> add(long user, String role, String content) {
        synchronized (locks[Math.floorMod(user, locks.length)]) {
            var message = memoryMapper.archive(user, role, content);
            return window(user, message);
        }
    }

    /** 读取账号窗口，避免与同账号的追加或回填交错。 */
    public List<ConversationMessage> getMessages(long user) {
        synchronized (locks[Math.floorMod(user, locks.length)]) {
            return window(user, null);
        }
    }

    /** 核对缓存与归档编号，缺失时回填，Redis 不可用时读取数据库。 */
    private List<ConversationMessage> window(long user, ConversationMessage added) {
        // 只核对索引中的 ID，避免 Redis 恢复后继续使用断线前的旧窗口。
        var expected = memoryMapper.recentIds(user, limit);
        try {
            if (added != null) redis.write(user, limit, List.of(added), false);
            var cached = redis.read(user);
            if (cached.stream().map(ConversationMessage::id).toList().equals(expected)) return cached;
        } catch (JsonProcessingException e) {
            log.warn("短期记忆格式异常，重新加载");
        } catch (RuntimeException e) {
            log.warn("Redis 不可用，改用聊天归档");
            return memoryMapper.recent(user, limit);
        }

        var restored = memoryMapper.recent(user, limit);
        try {
            redis.write(user, limit, restored, true);
        } catch (JsonProcessingException | RuntimeException e) {
            log.warn("短期记忆回填失败，使用聊天归档");
        }
        return restored;
    }
}
