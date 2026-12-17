package com.fitagent.service.memory;

import com.fitagent.model.MemoryItem;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

public class PreferenceMemory {

    private final Map<String, String> data = new ConcurrentHashMap<>();

    /** 规范化偏好键并覆盖旧值，忽略空键和空值。 */
    public void save(String key, String value) {
        if (key == null || key.isBlank() || value == null || value.isBlank()) return;
        String canonicalKey = PreferenceKeys.canonical(key, value.strip());
        if (!canonicalKey.isEmpty()) data.put(canonicalKey, value.strip());
    }

    /** 逐条规范化并加载偏好。 */
    public void saveBatch(Map<String, String> kvs) {
        if (kvs != null) {
            kvs.forEach(this::save);
        }
    }

    /** 将用户偏好渲染为提示词文本。 */
    public String buildContext() {
        if (data.isEmpty()) return "";
        String items = data.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(e -> e.getKey() + ": " + e.getValue())
                .collect(Collectors.joining("\n"));
        return "【用户偏好】\n" + items;
    }

    /** 返回偏好快照，避免调用方修改内部映射。 */
    public Map<String, String> getData() { return new LinkedHashMap<>(data); }

    /** 过滤历史记忆中已经由偏好层管理的个人信息。 */
    public String recallableContent(MemoryItem item) {
        String category = item.getCategory();
        if (PreferenceKeys.isProfileCategory(category)) return "";
        if (category != null && !"general".equalsIgnoreCase(category)) return item.getContent();
        // 旧版长期记忆的合并器用全角分号连接片段。
        return Arrays.stream(item.getContent().split("；", -1))
                .filter(part -> !PreferenceKeys.isLegacyField(part, data.keySet()))
                .collect(Collectors.joining("；"));
    }

    /** 判断长期条目是否含有旧版用户画像副本。 */
    public boolean containsLegacyCopy(MemoryItem item) {
        return !item.getContent().equals(recallableContent(item));
    }
}
