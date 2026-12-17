package com.fitagent.service.chat;

import com.fitagent.service.llm.LlmService;
import com.fitagent.service.chat.promptctx.ContextAssembler;
import com.fitagent.service.chat.promptctx.source.ProfileSource;
import com.fitagent.service.memory.MemoryService;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class ChatContextBuilder {
    private final LlmService llm;
    private final MemoryService memory;

    /** 注入查询向量生成服务。 */
    public ChatContextBuilder(LlmService llm, MemoryService memory) {
        this.llm = llm;
        this.memory = memory;
    }

    /** 组合用户偏好和相关记忆，召回失败时仍保留偏好。 */
    public String buildPrefix(String query) {
        List<String> recall = List.of();
        try {
            if (memory.hasItems()) recall = memory.recall(query, llm.embed(query));
        } catch (RuntimeException e) {
            LoggerFactory.getLogger(ChatContextBuilder.class).warn("长期记忆召回失败");
        }
        return ContextAssembler.assemble(ProfileSource.render(memory.profile()), recall);
    }
}
