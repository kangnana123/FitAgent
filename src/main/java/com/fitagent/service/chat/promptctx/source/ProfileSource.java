package com.fitagent.service.chat.promptctx.source;

import com.fitagent.service.memory.PreferenceMemory;

import java.util.List;
import java.util.TreeMap;

public final class ProfileSource {
    /** 限制工具类实例化。 */
    private ProfileSource() {}

    /** 按键名排序偏好，保持提示词顺序稳定。 */
    public static List<String> render(PreferenceMemory profile) {
        return new TreeMap<>(profile.getData()).entrySet().stream()
                .map(entry -> entry.getKey() + ": " + entry.getValue()).toList();
    }
}
