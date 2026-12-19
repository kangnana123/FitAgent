package com.fitagent.service.chat;

import com.fitagent.service.memory.ShortTermMemory;
import com.fitagent.model.Rag.Turn;
import com.fitagent.service.rag.RagService;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

@Service
public class ChatApplicationService {
    private final ShortTermMemory history;
    private final PreferenceWriter preferences;
    private final MemoryWriter writer;
    private final ChatContextBuilder context;
    private final RagService rag;

    /** 注入短期记忆、异步写入器和上下文构建器。 */
    public ChatApplicationService(ShortTermMemory history, PreferenceWriter preferences,
                                  MemoryWriter writer, ChatContextBuilder context, RagService rag) {
        this.history = history;
        this.preferences = preferences;
        this.writer = writer;
        this.context = context;
        this.rag = rag;
    }

    /** 私人模式跳过共享窗口、偏好提取和长期记忆。 */
    public Turn prepareRag(long user, String query) {
        return rag.prepare(user, query);
    }

    /** 私人模式只归档当前用户的完整问答。 */
    public void completeRag(long user, String query, String answer) {
        rag.complete(user, query, answer);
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
