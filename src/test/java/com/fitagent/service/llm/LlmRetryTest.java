package com.fitagent.service.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitagent.controller.ChatController;
import com.fitagent.mapper.MinioMapper;
import com.fitagent.service.chat.ChatApplicationService;
import com.fitagent.service.fitness.FitnessLlmService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.ByteArrayOutputStream;
import java.io.InterruptedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.List;
import java.util.concurrent.*;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class LlmRetryTest {
    private record Reply(int status, String body) {}
    private static final String DELTA = "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\n";
    private static final String DONE = "data: [DONE]\n\n";
    private static final Reply OK = new Reply(200, DELTA + DONE);
    private static final Reply UNAVAILABLE = new Reply(503, "private upstream error");
    private final ObjectMapper json = new ObjectMapper();
    private final ConcurrentLinkedQueue<Reply> replies = new ConcurrentLinkedQueue<>();
    private final List<Long> arrivals = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private URI endpoint;

    /** 按顺序模拟供应商响应，记录每次实际到达的时间。 */
    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                arrivals.add(System.nanoTime());
                var reply = replies.poll();
                if (reply == null) reply = UNAVAILABLE;
                byte[] bytes = reply.body().getBytes(UTF_8);
                exchange.sendResponseHeaders(reply.status(), bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    /** 关闭模拟端点。 */
    @AfterEach
    void stop() {
        server.stop(0);
    }

    /** 使用唯一许可证和短测试间隔验证重试。 */
    private LlmService service(int retries, int delayMs) {
        var config = new LlmConfig(endpoint, "test", "test", 2000, 2000, 1, 100, retries, delayMs);
        return new LlmService(json, config, "", "", "", 2000, 2000);
    }

    /** 配置可以减少或关闭重试，不能突破用户指定的上限。 */
    @Test
    void enforcesRetryLimit() {
        assertThatIllegalArgumentException().isThrownBy(() -> service(4, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> service(-1, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> service(3, 0));
        assertThatThrownBy(() -> service(0, 1).chat("", List.of()))
                .isInstanceOf(LlmProviderException.class).hasMessageNotContaining("已重试");
        assertThat(arrivals).hasSize(1);
    }

    /** 连接失败和首段前断流使用同一组指数退避间隔，最后一次成功不再重试。 */
    @Test
    void recoversBeforeFirstDelta() throws Exception {
        replies.addAll(List.of(new Reply(429, ""), UNAVAILABLE, new Reply(200, DONE), OK));
        try (var stream = service(3, 50).openStream(List.of())) {
            assertThat(stream.next()).isEqualTo("ok");
            assertThat(stream.next()).isNull();
        }
        assertThat(arrivals).hasSize(4);
        for (int i = 0; i < 3; i++) {
            long elapsed = arrivals.get(i + 1) - arrivals.get(i);
            assertThat(elapsed).isGreaterThanOrEqualTo(MILLISECONDS.toNanos(50L << i));
        }
    }

    /** 四次上游失败只提示一次，限流和用户消息归档只执行一次。 */
    @Test
    void exhaustedChatReturnsSafeMessage() throws Exception {
        var chat = mock(ChatApplicationService.class);
        var limits = mock(AiRateLimitService.class);
        var controller = new ChatController(json, service(3, 1), chat, limits);
        MockMvcBuilders.standaloneSetup(controller).build()
                .perform(post("/api/chat/stream").sessionAttr("userId", 9L)
                        .contentType(APPLICATION_JSON).content("{\"message\":\"你好\"}"))
                .andExpect(status().isBadGateway()).andExpect(request().asyncNotStarted())
                .andExpect(jsonPath("$.code").value("LLM_UNAVAILABLE"))
                .andExpect(jsonPath("$.message").value("模型服务暂时不可用，已重试 3 次仍失败，请稍后再试"));
        assertThat(arrivals).hasSize(4);
        verify(limits).requireQuota(9L);
        verify(chat).prepare("你好");
        verify(chat, never()).complete(anyString(), anyString());
    }

    /** 明确拒绝的请求立即终止，响应正文不向用户透传。 */
    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 404, 413})
    void permanentRejectionStopsImmediately(int status) {
        replies.add(new Reply(status, "private upstream error"));
        assertThatThrownBy(() -> service(3, 1).chat("", List.of()))
                .isInstanceOf(LlmProviderException.class).hasMessageNotContaining("private").hasMessageNotContaining("已重试");
        assertThat(arrivals).hasSize(1);
    }

    /** 供应商网关超时耗尽指定次数后，保留聊天接口的超时状态和实际重试次数。 */
    @Test
    void exhaustedTimeoutReturnsGatewayTimeout() throws Exception {
        var timeout = new Reply(504, "");
        replies.addAll(List.of(timeout, timeout, timeout));
        var controller = new ChatController(json, service(2, 1), mock(ChatApplicationService.class),
                mock(AiRateLimitService.class));
        MockMvcBuilders.standaloneSetup(controller).build()
                .perform(post("/api/chat/stream").sessionAttr("userId", 9L)
                        .contentType(APPLICATION_JSON).content("{\"message\":\"你好\"}"))
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.code").value("LLM_TIMEOUT"))
                .andExpect(jsonPath("$.message").value("模型响应超时，已重试 2 次仍失败，请稍后再试"));
        assertThat(arrivals).hasSize(3);
    }

    /** 已发送片段的聊天不可重放，用户能看到断流错误。 */
    @Test
    void partialChatIsNotReplayed() throws Exception {
        replies.addAll(List.of(new Reply(200, DELTA), OK));
        var chat = mock(ChatApplicationService.class);
        var controller = new ChatController(json, service(3, 1), chat, mock(AiRateLimitService.class));
        var request = new MockHttpServletRequest();
        request.getSession().setAttribute("userId", 1L);
        var output = new ByteArrayOutputStream();
        controller.stream(json.createObjectNode().put("message", "你好"), request).getBody().writeTo(output);
        assertThat(output.toString(UTF_8)).containsOnlyOnce("event: delta").containsOnlyOnce("event: error")
                .doesNotContain("event: done");
        assertThat(arrivals).hasSize(1);
        verify(chat, never()).complete(anyString(), anyString());
    }

    /** 非流式调用可丢弃部分回答，重试只返回新一轮文本。 */
    @Test
    void retryDiscardsPartialAnswer() throws Exception {
        replies.addAll(List.of(new Reply(200, DELTA), OK));
        assertThat(service(3, 1).chat("记忆", List.of())).isEqualTo("ok");
        assertThat(arrivals).hasSize(2);
    }

    /** 非法 JSON 和供应商错误交替出现时，不能叠加两层重试。 */
    @Test
    void visionValidationSharesBudget() throws Exception {
        var fitness = new FitnessLlmService(service(3, 1), json, mock(MinioMapper.class));
        var valid = new Reply(200, DELTA.replace("ok", "{}") + DONE);
        replies.addAll(List.of(UNAVAILABLE, OK, UNAVAILABLE, OK, valid));
        assertThatThrownBy(() -> fitness.ask("review", "", List.of(), result -> true))
                .isInstanceOf(LlmProviderException.class).hasMessageContaining("已重试 3 次");
        assertThat(arrivals).hasSize(4);
        assertThat(fitness.ask("review", "", List.of(), result -> true)).isEqualTo(json.createObjectNode());
    }

    /** 退避期间其他请求能使用唯一许可证，中断后不再访问上游。 */
    @Test
    void interruptedBackoffDoesNotHoldPermit() throws Exception {
        replies.addAll(List.of(UNAVAILABLE, OK));
        var llm = service(3, 5000);
        var pending = new FutureTask<>(() -> {
            assertThatThrownBy(() -> llm.chat("记忆", List.of())).isInstanceOf(InterruptedIOException.class);
            return Thread.currentThread().isInterrupted();
        });
        var thread = Thread.ofPlatform().start(pending);
        try {
            await().atMost(2, SECONDS).until(() -> arrivals.size() == 1
                    && thread.getState() == Thread.State.TIMED_WAITING);
            assertThat(llm.vision("视频", List.of())).isEqualTo("ok");
        } finally {
            thread.interrupt();
        }
        assertThat(pending.get(2, SECONDS)).isTrue();
        assertThat(arrivals).hasSize(2);
    }
}
