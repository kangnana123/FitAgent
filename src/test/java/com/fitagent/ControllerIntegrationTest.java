package com.fitagent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@EnabledIfSystemProperty(named = "memory.integration", matches = "true")
class ControllerIntegrationTest extends MemoryTestSupport {
    @Autowired MockMvc mvc;
    @Autowired com.fitagent.service.memory.ShortTermMemory history;

    /** 验证注册、重复注册、登录和携带会话查询记忆的完整路由。 */
    @Test
    void registerLoginAndReadMemory() throws Exception {
        String body = """
                {"username":"%s","password":"%s"}
                """.formatted(UUID.randomUUID(), UUID.randomUUID());
        mvc.perform(post("/api/auth/register").contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.id").isNumber());
        mvc.perform(post("/api/auth/register").contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("USERNAME_EXISTS"));
        var login = mvc.perform(post("/api/auth/login").contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn();
        var session = (MockHttpSession) login.getRequest().getSession(false);
        history.add("user", "共享窗口");
        mvc.perform(get("/api/memory").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.short_term[0].content").value("共享窗口")).andExpect(jsonPath("$.long_term").isEmpty())
                .andExpect(jsonPath("$.preference").isMap());
    }

    /** 不同会话均读取同一个短期窗口。 */
    @Test
    void sharesHistoryAcrossSessions() throws Exception {
        history.add("user", "跨会话记录");
        for (long id : new long[]{1, 2}) {
            var session = new MockHttpSession();
            session.setAttribute("userId", id);
            mvc.perform(get("/api/memory").session(session))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.short_term[0].content").value("跨会话记录"));
        }
    }

    /** 验证聊天与记忆查询都拒绝未登录请求。 */
    @Test
    void rejectsAnonymousRequests() throws Exception {
        mvc.perform(get("/api/memory")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/chat/stream").contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }
}
