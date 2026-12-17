package com.fitagent.service.chat.promptctx.source;

import com.fitagent.service.chat.promptctx.Schemas;
import com.fitagent.model.MemoryItem;
import com.fitagent.service.memory.PreferenceMemory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class RecallSource {
    /** 限制工具类实例化。 */
    private RecallSource() {}

    /** 按聊天分类和偏好去重规则筛选得分靠前的条目。 */
    public static List<String> select(List<MemoryItem> hits, PreferenceMemory preferences, int topK) {
        List<String> result = new ArrayList<>();
        for (MemoryItem hit : hits) {
            if (!Schemas.CHAT_CATEGORIES.contains(hit.getCategory())) continue;
            String content = preferences.recallableContent(hit);
            if (content.isBlank()) continue;
            result.add(String.format(Locale.ROOT, "%s（重要性=%.2f, 综合分=%.2f）",
                    content, hit.getImportance(), hit.getScore()));
            if (result.size() == topK) break;
        }
        return result;
    }
}
