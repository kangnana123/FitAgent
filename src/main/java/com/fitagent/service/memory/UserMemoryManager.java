package com.fitagent.service.memory;

import com.fitagent.config.MemoryConfig;
import com.fitagent.service.chat.promptctx.source.RecallSource;
import com.fitagent.mapper.MemoryMapper;
import com.fitagent.model.MemoryItem;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class UserMemoryManager {
    private final Map<Long, State> users = new ConcurrentHashMap<>();
    private final MemoryMapper memoryMapper;
    private final MemoryConfig config;

    /** 注入记忆存储和整理参数。 */
    public UserMemoryManager(MemoryMapper memoryMapper, MemoryConfig config) {
        this.memoryMapper = memoryMapper;
        this.config = config;
    }

    /** 为同一账号复用独立的记忆状态。 */
    public State forUser(long user) {
        return users.computeIfAbsent(user, State::new);
    }

    public final class State {
        private final long user;
        private final PreferenceMemory profile = new PreferenceMemory();
        private LongTermMemory memory;

        /** 初始化账号并恢复已保存的偏好。 */
        private State(long user) {
            this.user = user;
            memoryMapper.preferences(user).forEach((k, v) -> profile.save(k, PreferenceKeys.restoreValue(k, v)));
        }

        /** 首次访问时加载长期记忆并绑定当前用户的偏好过滤器。 */
        private LongTermMemory memory() {
            if (memory == null) {
                var restored = new LongTermMemory();
                restored.setConsolidationConfig(config);
                restored.setArchivedProfileFilter(profile::containsLegacyCopy);
                memoryMapper.load(user).forEach(restored::storeItem);
                memory = restored;
            }
            return memory;
        }

        /** 返回当前账号的偏好管理对象。 */
        public PreferenceMemory profile() { return profile; }

        /** 先持久化偏好，再更新内存中的键值。 */
        public void savePreferences(Map<String, String> updates) {
            if (updates.isEmpty()) return;
            memoryMapper.savePreferences(user, updates);
            profile.saveBatch(updates);
        }

        /** 判断是否有可检索的记忆，空库时跳过向量请求。 */
        public synchronized boolean hasItems() { return memory().size() > 0; }

        /** 返回当前账号的长期记忆列表副本。 */
        public synchronized List<MemoryItem> items() {
            return memory().getItems();
        }

        /** 按相关度检索记忆、记录访问时间并筛选聊天上下文。 */
        public synchronized List<String> recall(String query, List<Double> vector) {
            var hits = memory().recall(query, Integer.MAX_VALUE, vector);
            memoryMapper.touch(user, hits);
            return RecallSource.select(hits, profile, config.topK());
        }

        /** 去重并持久化分类条目，达到触发计数时整理记忆。 */
        public synchronized void store(String content, double importance, List<Double> vector,
                                       String category, List<String> tags, String slot) {
            try {
                var ltm = memory();
                boolean added = ltm.storeClassified(content, importance, vector, category, tags, slot);
                MemoryItem item = ltm.lastStored();
                item.setUserId(user);
                if (added) ltm.syncLastItemPGID(memoryMapper.insert(item));
                else memoryMapper.update(item);
                if (ltm.needConsolidation()) {
                    var result = ltm.consolidate();
                    memoryMapper.saveConsolidation(user, result.deleteFromDB, ltm.getItems());
                }
            } catch (RuntimeException failure) {
                // 写库失败后以持久化记录为准，下一次访问重新加载。
                memory = null;
                throw failure;
            }
        }
    }
}
