package com.fitagent.service.chat.promptctx;

import java.util.Set;

public final class Schemas {
    /** 限制聊天槽位配置类实例化。 */
    private Schemas() {}

    public static final Set<String> CHAT_CATEGORIES = Set.of("episodic", "fact", "general");
    public static final int PROFILE_BUDGET = 300;
    public static final int RECALL_BUDGET = 400;
}
