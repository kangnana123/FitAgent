package com.fitagent.service.memory;

import org.springframework.stereotype.Service;

import java.util.Map;

@Service
public class MemoryService {
    private final ShortTermMemory history;
    private final UserMemoryManager users;

    /** 注入短期窗口和账号记忆管理器。 */
    public MemoryService(ShortTermMemory history, UserMemoryManager users) {
        this.history = history;
        this.users = users;
    }

    /** 汇总当前账号的三层记忆，对外隐藏短期消息的数据库编号。 */
    public Map<String, Object> snapshot(long user) {
        var state = users.forUser(user);
        var messages = history.getMessages(user).stream().map(m -> Map.of(
                "role", m.role(), "content", m.content(), "timestamp", m.timestamp())).toList();
        return Map.of("short_term", messages, "long_term", state.items(), "preference", state.profile().getData());
    }
}
