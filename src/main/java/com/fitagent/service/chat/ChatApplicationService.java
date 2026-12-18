package com.fitagent.service.chat;

import com.fitagent.service.memory.ShortTermMemory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

@Service
public class ChatApplicationService {
    private final ShortTermMemory history;
    private final PreferenceWriter preferences;
    private final MemoryWriter writer;
    private final ChatContextBuilder context;

    /** 注入短期记忆、异步写入器和上下文构建器。 */
    public ChatApplicationService(ShortTermMemory history, PreferenceWriter preferences,
                                  MemoryWriter writer, ChatContextBuilder context) {
        this.history = history;
        this.preferences = preferences;
        this.writer = writer;
        this.context = context;
    }

    /** 模型调用前归档用户消息，提交偏好提取并组装三层记忆。 */
    public List<Map<String, String>> prepare(String query) {
        var window = history.add("user", query);
        preferences.submit(query);
        return ChatHistoryAdapter.buildHistory(context.buildPrefix(query), window);
    }

    /** 模型正常结束后保存完整回答，并异步提取长期记忆。 */
    public void complete(String query, String answer) {
        history.add("assistant", answer);
        writer.writeAfterReply(query, answer);
    }
}
