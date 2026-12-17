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
class ControllerIntegrationTest {
    @Autowired MockMvc mvc;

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
        mvc.perform(get("/api/memory").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.short_term").isEmpty()).andExpect(jsonPath("$.long_term").isEmpty())
                .andExpect(jsonPath("$.preference").isEmpty());
    }

    /** 验证聊天与记忆查询都拒绝未登录请求。 */
    @Test
    void rejectsAnonymousRequests() throws Exception {
        mvc.perform(get("/api/memory")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/chat/stream").contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }
}
