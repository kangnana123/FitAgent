package com.fitagent.service.memory;

import com.fitagent.config.MemoryConfig;
import com.fitagent.mapper.MemoryMapper;
import com.fitagent.model.MemoryItem;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class MemoryService {
    private static final Set<String> CHAT_CATEGORIES = Set.of("episodic", "fact", "general");
    private final ShortTermMemory history;
    private final MemoryMapper memoryMapper;
    private final MemoryConfig config;
    private final PreferenceMemory profile = new PreferenceMemory();
    private LongTermMemory memory;

    /** 初始化唯一的记忆服务，恢复持久化偏好。 */
    public MemoryService(ShortTermMemory history, MemoryMapper memoryMapper, MemoryConfig config) {
        this.history = history;
        this.memoryMapper = memoryMapper;
        this.config = config;
        memoryMapper.preferences().forEach((k, v) -> profile.save(k, PreferenceKeys.restoreValue(k, v)));
    }

    /** 汇总三层记忆，隐藏归档消息编号。 */
    public Map<String, Object> snapshot() {
        var messages = history.getMessages().stream().map(m -> Map.of(
                "role", m.role(), "content", m.content(), "timestamp", m.timestamp())).toList();
        return Map.of("short_term", messages, "long_term", items(), "preference", profile.getData());
    }

    /** 首次访问时加载长期记忆并绑定偏好过滤器。 */
    private LongTermMemory memory() {
        if (memory == null) {
            var restored = new LongTermMemory();
            restored.setConsolidationConfig(config);
            restored.setArchivedProfileFilter(profile::containsLegacyCopy);
            memoryMapper.load().forEach(restored::storeItem);
            memory = restored;
        }
        return memory;
    }

    /** 返回偏好管理对象。 */
    public PreferenceMemory profile() { return profile; }

    /** 先持久化偏好，再更新内存中的键值。 */
    public void savePreferences(Map<String, String> updates) {
        if (updates.isEmpty()) return;
        memoryMapper.savePreferences(updates);
        profile.saveBatch(updates);
    }

    /** 判断是否有可检索的记忆，空库时跳过向量请求。 */
    public synchronized boolean hasItems() { return memory().size() > 0; }

    /** 返回长期记忆列表副本。 */
    public synchronized List<MemoryItem> items() {
        return memory().getItems();
    }

    /** 按相关度检索记忆、记录访问时间并筛选聊天上下文。 */
    public synchronized List<String> recall(String query, List<Double> vector) {
        var hits = memory().recall(query, Integer.MAX_VALUE, vector);
        memoryMapper.touch(hits);
        return hits.stream()
                .filter(item -> CHAT_CATEGORIES.contains(item.getCategory()))
                .map(profile::recallableContent)
                .filter(content -> !content.isBlank())
                .limit(config.topK())
                .toList();
    }

    /** 去重并持久化分类条目，达到触发计数时整理记忆。 */
    public synchronized void store(String content, double importance, List<Double> vector,
                                   String category, List<String> tags) {
        try {
            var ltm = memory();
            boolean added = ltm.storeClassified(content, importance, vector, category, tags);
            MemoryItem item = ltm.lastStored();
            if (added) ltm.syncLastItemPGID(memoryMapper.insert(item));
            else memoryMapper.update(item);
            if (ltm.needConsolidation()) {
                var result = ltm.consolidate();
                memoryMapper.saveConsolidation(result.deleteFromDB, ltm.getItems());
            }
        } catch (RuntimeException failure) {
            // 写库失败后以持久化记录为准，下一次访问重新加载。
            memory = null;
            throw failure;
        }
    }
}
