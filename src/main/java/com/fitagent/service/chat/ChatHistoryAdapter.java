package com.fitagent.service.chat;

import com.fitagent.model.ConversationMessage;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class ChatHistoryAdapter {
    /** 限制工具类实例化。 */
    private ChatHistoryAdapter() {}

    /** 将系统提示和已包含本轮问题的窗口转换为模型消息。 */
    static List<Map<String, String>> buildHistory(String system, List<ConversationMessage> window) {
        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", system));
        // 窗口已经包含本次用户输入。
        for (var message : window) {
            if ("user".equals(message.role()) || "assistant".equals(message.role())) {
                messages.add(Map.of("role", message.role(), "content", message.content()));
            }
        }
        return messages;
    }
}
