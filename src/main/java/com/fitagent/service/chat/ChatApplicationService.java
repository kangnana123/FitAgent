package com.fitagent.service.chat;

import com.fitagent.service.memory.ShortTermMemory;
import com.fitagent.service.memory.UserMemoryManager;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

@Service
public class ChatApplicationService {
    private final ShortTermMemory history;
    private final UserMemoryManager users;
    private final PreferenceWriter preferences;
    private final MemoryWriter writer;
    private final ChatContextBuilder context;

    /** 注入短期记忆、账号状态、异步写入器和上下文构建器。 */
    public ChatApplicationService(ShortTermMemory history, UserMemoryManager users, PreferenceWriter preferences,
                                  MemoryWriter writer, ChatContextBuilder context) {
        this.history = history;
        this.users = users;
        this.preferences = preferences;
        this.writer = writer;
        this.context = context;
    }

    /** 模型调用前归档用户消息，提交偏好提取并组装三层记忆。 */
    public List<Map<String, String>> prepare(long user, String query) {
        var window = history.add(user, "user", query);
        var state = users.forUser(user);
        preferences.submit(state, query);
        return ChatHistoryAdapter.buildHistory(context.buildPrefix(state, query), window);
    }

    /** 模型正常结束后保存完整回答，并异步提取长期记忆。 */
    public void complete(long user, String answer) {
        history.add(user, "assistant", answer);
        writer.writeAfterReply(users.forUser(user), answer);
    }
}
