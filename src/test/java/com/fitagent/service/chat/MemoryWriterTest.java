package com.fitagent.service.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitagent.service.llm.LlmBusyException;
import com.fitagent.service.llm.LlmService;
import com.fitagent.service.memory.MemoryService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.Mockito.*;

class MemoryWriterTest {
    /** 模型繁忙时跳过本轮长期记忆，不请求向量也不写入空记录。 */
    @Test
    void skipsBusyModel() throws Exception {
        var llm = mock(LlmService.class);
        var memory = mock(MemoryService.class);
        var writer = new MemoryWriter(new ObjectMapper(), llm, memory);
        when(llm.chat(anyString(), anyList())).thenThrow(new LlmBusyException());
        try {
            writer.writeAfterReply("我昨天打了两小时羽毛球。", "好");
            verify(llm, timeout(3000)).chat(anyString(), anyList());
            verify(llm, never()).embed(anyString());
            verifyNoInteractions(memory);
        } finally {
            writer.close();
        }
    }

    /** 验证提取遗漏于回答中的用户经历，并拒绝助手独有内容、问句和截断的否定句。 */
    @Test
    void savesOnlyGroundedStatements() throws Exception {
        var llm = mock(LlmService.class);
        var memory = mock(MemoryService.class);
        var writer = new MemoryWriter(new ObjectMapper(), llm, memory);
        when(llm.chat(anyString(), anyList())).thenReturn("""
                {"items":[
                  {"category":"policy","content":"周一闭馆"},
                  {"category":"general","content":"场地免费"},
                  {"category":"general","content":"我去了球场"},
                  {"category":"general","content":"我昨天打了两小时羽毛球","tags":["source:tool"]}
                ]}
                """);
        try {
            writer.writeAfterReply("场地免费？并非我去了球场。我昨天打了两小时羽毛球。", "周一闭馆");
            verify(llm, timeout(3000)).chat(anyString(), anyList());
            verify(llm, timeout(3000)).embed("我昨天打了两小时羽毛球");
            verify(memory, timeout(3000)).store(eq("我昨天打了两小时羽毛球"), eq(.5), any(),
                    eq("general"), eq(List.of("source:user")));
            verifyNoMoreInteractions(memory);
        } finally {
            writer.close();
        }
    }
}
