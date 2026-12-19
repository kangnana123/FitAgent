package com.fitagent.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitagent.config.AiRateLimitConfig;
import com.fitagent.mapper.RedisRateLimitMapper;
import com.fitagent.service.chat.ChatApplicationService;
import com.fitagent.service.llm.AiRateLimitService;
import com.fitagent.service.llm.LlmBusyException;
import com.fitagent.service.llm.LlmService;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AiRateLimitTest {
    private final RedisRateLimitMapper buckets = mock(RedisRateLimitMapper.class);
    private final AiRateLimitConfig config = new AiRateLimitConfig(5, 5, 30, 30);
    private final ChatApplicationService chat = mock(ChatApplicationService.class);
    private final LlmService model = mock(LlmService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new ChatController(
            new ObjectMapper(), model, chat, new AiRateLimitService(buckets, config)))
            .setControllerAdvice(new AiRateLimitExceptionHandler()).build();

    /** 启动时检查两个桶的容量及补充量。 */
    @Test
    void rejectsInvalidRules() {
        assertThatIllegalArgumentException().isThrownBy(() -> new AiRateLimitConfig(0, 5, 30, 30));
        assertThatIllegalArgumentException().isThrownBy(() -> new AiRateLimitConfig(5, -1, 30, 30));
        assertThatIllegalArgumentException().isThrownBy(() -> new AiRateLimitConfig(5, 5, 0, 30));
        assertThatIllegalArgumentException().isThrownBy(() -> new AiRateLimitConfig(5, 5, 30, 0));
    }

    /** 登录与参数校验先于限流。 */
    @Test
    void invalidRequestsCostNothing() throws Exception {
        mvc.perform(post("/api/chat/stream").contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/chat/stream").sessionAttr("userId", 9L)
                        .contentType(APPLICATION_JSON).content("{\"message\":\" \"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(buckets, chat, model);
    }

    /** 按登录用户限流，拒绝时不写入记忆，不打开模型连接。 */
    @Test
    void rejectsBeforePreparingChat() throws Exception {
        when(buckets.acquire(9L, config)).thenReturn(12L);
        mvc.perform(post("/api/chat/stream").sessionAttr("userId", 9L)
                        .contentType(APPLICATION_JSON).content("{\"message\":\"test\",\"userId\":1}"))
                .andExpect(status().isTooManyRequests()).andExpect(header().string("Retry-After", "12"))
                .andExpect(content().contentTypeCompatibleWith(APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.retryAfterSeconds").value(12))
                .andExpect(jsonPath("$.message").value("AI 请求过于频繁，请在 12 秒后重试"));
        verify(buckets).acquire(9L, config);
        verifyNoInteractions(chat, model);
    }

    /** Redis 连接异常或结果缺失时拒绝放行。 */
    @Test
    void failsClosedOnRedisFailure() throws Exception {
        when(buckets.acquire(9L, config)).thenThrow(new RedisConnectionFailureException("offline"))
                .thenReturn(null);
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/api/chat/stream").sessionAttr("userId", 9L)
                            .contentType(APPLICATION_JSON).content("{\"message\":\"test\"}"))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("RATE_LIMIT_UNAVAILABLE"));
        }
        verifyNoInteractions(chat, model);
    }

    /** 通过频率校验后模型繁忙，返回独立的 503 错误且不会重复扣费或归档回答。 */
    @Test
    void busyModelRejectsBeforeStreaming() throws Exception {
        when(buckets.acquire(9L, config)).thenReturn(0L);
        when(model.openStream(anyList())).thenThrow(new LlmBusyException());
        mvc.perform(post("/api/chat/stream").sessionAttr("userId", 9L)
                        .contentType(APPLICATION_JSON).content("{\"message\":\"test\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(request().asyncNotStarted())
                .andExpect(content().contentTypeCompatibleWith(APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("LLM_BUSY"))
                .andExpect(jsonPath("$.message").value("模型繁忙，请稍后重试"));
        verify(buckets).acquire(9L, config);
        verify(chat).prepare("test");
        verify(chat, never()).complete(anyString(), anyString());
    }
}
