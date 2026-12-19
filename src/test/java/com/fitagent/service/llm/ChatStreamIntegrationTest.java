package com.fitagent.service.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitagent.service.chat.*;
import com.fitagent.controller.ChatController;
import com.fitagent.mapper.MemoryMapper;
import com.fitagent.mapper.RedisMemoryMapper;
import com.fitagent.service.memory.ShortTermMemory;
import com.fitagent.service.memory.MemoryService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.jdbc.JdbcTest;
import org.springframework.context.annotation.Import;
import com.fitagent.MemoryTestSupport;
import com.fitagent.config.MemoryConfig;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@JdbcTest(properties = "spring.sql.init.mode=never")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ImportAutoConfiguration({RedisAutoConfiguration.class, JacksonAutoConfiguration.class})
@Import({MemoryConfig.class, LlmConfig.class, MemoryMapper.class, RedisMemoryMapper.class, ShortTermMemory.class})
@Transactional
@EnabledIfSystemProperty(named = "memory.integration", matches = "true")
class ChatStreamIntegrationTest extends MemoryTestSupport {
    @Autowired ObjectMapper json;
    @Autowired LlmConfig config;
    @Autowired MemoryConfig memoryConfig;
    @Autowired MemoryMapper memoryMapper;
    @Autowired ShortTermMemory history;
    private MemoryService memory;
    private final MemoryWriter writer = mock(MemoryWriter.class);
    private final PreferenceWriter preferences = mock(PreferenceWriter.class);
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private HttpServer server;
    private volatile JsonNode sent;

    /** 创建临时记忆、模拟会话和本地模型端点。 */
    @BeforeEach
    void prepare() throws Exception {
        memory = new MemoryService(history, memoryMapper, memoryConfig);
        request.getSession().setAttribute("userId", 1L);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    }

    /** 关闭本地模型端点。 */
    @AfterEach
    void cleanup() {
        if (server != null) server.stop(0);
    }

    /** 模拟正常结束或提前断开的模型响应，收集 SSE 输出。 */
    private String stream(boolean complete) throws Exception {
        server.createContext("/", exchange -> {
            try (exchange) {
                sent = json.readTree(exchange.getRequestBody());
                String response = """
                        data: {"choices":[{"delta":{"content":"周一"}}]}

                        data: {"choices":[{"delta":{"content":"闭馆"}}]}

                        """ + (complete ? "data: [DONE]\n\n" : "");
                byte[] bytes = response.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        URI endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        var local = new LlmConfig(endpoint, config.model, UUID.randomUUID().toString(),
                config.connectTimeoutMs, config.readTimeoutMs, config.maxConcurrency, config.permitTimeoutMs,
                config.maxRetries, config.retryInitialDelayMs);
        var chat = new ChatApplicationService(history, preferences, writer,
                new ChatContextBuilder(mock(LlmService.class), memory), mock(com.fitagent.service.rag.RagService.class));
        var llm = new LlmService(json, local, "", "", "", config.connectTimeoutMs, config.readTimeoutMs);
        var controller = new ChatController(json, llm, chat, mock(AiRateLimitService.class));
        var body = controller.stream(json.createObjectNode().put("message", "场馆周一闭馆"), request).getBody();
        var output = new ByteArrayOutputStream();
        body.writeTo(output);
        return output.toString(UTF_8);
    }

    /** 验证三层上下文注入并且完整回答只归档一次。 */
    @Test
    void injectsThreeLayersAndArchivesOneCompleteReply() throws Exception {
        memory.savePreferences(Map.of("运动偏好", "羽毛球", "备注", "长".repeat(410)));
        memory.store("场馆周一闭馆", .5, null, "general", List.of());
        history.add("user", "上轮问题");
        history.add("assistant", "上轮回答");
        assertThat(stream(true)).contains("event: delta", "event: done").doesNotContain("event: error");
        var messages = sent.path("messages");
        assertThat(messages.size()).isEqualTo(4);
        assertThat(messages.get(0).path("content").asText()).contains("羽毛球", "场馆周一闭馆", "长".repeat(410))
                .doesNotContain("综合分=", "重要性=");
        assertThat(messages.get(2).path("content").asText()).isEqualTo("上轮回答");
        assertThat(messages.get(3).path("content").asText()).isEqualTo("场馆周一闭馆");
        assertThat(memoryMapper.recent(10)).hasSize(4);
        assertThat(memoryMapper.recent(1).getFirst().content()).isEqualTo("周一闭馆");
        verify(preferences).submit("场馆周一闭馆");
        verify(writer).writeAfterReply("场馆周一闭馆", "周一闭馆");
    }

    /** 验证中途断流时不保存残缺回答。 */
    @Test
    void interruptedReplyNeverEntersMemory() throws Exception {
        assertThat(stream(false)).contains("event: error").doesNotContain("event: done");
        assertThat(memoryMapper.recent(10)).hasSize(1);
        assertThat(history.getMessages().getFirst().role()).isEqualTo("user");
        verifyNoInteractions(writer);
    }
}
