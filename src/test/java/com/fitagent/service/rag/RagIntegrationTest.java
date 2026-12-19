package com.fitagent.service.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitagent.config.*;
import com.fitagent.controller.RagDocumentController;
import com.fitagent.controller.ChatController;
import com.fitagent.service.chat.*;
import com.fitagent.service.llm.AiRateLimitService;
import com.fitagent.service.memory.ShortTermMemory;
import org.springframework.mock.web.MockHttpServletRequest;
import java.io.ByteArrayOutputStream;
import com.fitagent.mapper.*;
import com.fitagent.service.llm.LlmService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.*;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@JdbcTest(properties = "spring.sql.init.mode=never")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@ComponentScan(basePackageClasses = LlmService.class, useDefaultFilters = false,
        includeFilters = @ComponentScan.Filter(type = FilterType.REGEX, pattern = ".*[.]LlmConfig"))
@Import({RagConfig.class, MemoryConfig.class, RagDocumentMapper.class, RagIndexMapper.class, RagVectorMapper.class,
        RagEsMapper.class, DocumentParser.class, TextSplitter.class, RagDocumentService.class,
        HybridSearchService.class, RagService.class, LlmService.class})
@EnabledIfSystemProperty(named = "rag.integration", matches = "true")
@Sql(statements = {
        "CREATE TEMP TABLE rag_document (LIKE public.rag_document INCLUDING ALL) ON COMMIT DROP",
        "CREATE TEMP TABLE rag_chunk (LIKE public.rag_chunk INCLUDING ALL) ON COMMIT DROP",
        "CREATE TEMP TABLE rag_chat_history (LIKE public.rag_chat_history INCLUDING ALL) ON COMMIT DROP"
})
class RagIntegrationTest {
    private static final String INDEX = "fitagent_rag_test_" + UUID.randomUUID();
    private static HttpServer embedding;
    private static volatile String lastPrompt;
    @Autowired RagDocumentService library;
    @Autowired RagDocumentMapper docs;
    @Autowired RagIndexMapper tasks;
    @Autowired RagVectorMapper vectors;
    @Autowired RagEsMapper es;
    @Autowired LlmService llm;
    @Autowired RagConfig config;
    @Autowired HybridSearchService search;
    @Autowired RagService rag;
    @Autowired ObjectMapper json;
    @Value("${FITAGENT_ES_URL}") String esUrl;

    /** 使用本机 HTTP 模拟服务验证真实 Embedding 编解码，绝不调用外部模型。 */
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        embedding = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        embedding.createContext("/v1/embeddings", exchange -> {
            try (exchange) {
                String request = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
                String vector = request.contains("无关") ? "[0,1]" : "[1,0]";
                var data = ("{\"data\":[{\"embedding\":" + vector + "}]}").getBytes(UTF_8);
                exchange.sendResponseHeaders(200, data.length);
                exchange.getResponseBody().write(data);
            }
        });
        embedding.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                lastPrompt = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
                var data = "data: {\"choices\":[{\"delta\":{\"content\":\"全脚掌 [1]\"}}]}\n\ndata: [DONE]\n\n"
                        .getBytes(UTF_8);
                exchange.sendResponseHeaders(200, data.length);
                exchange.getResponseBody().write(data);
            }
        });
        embedding.start();
        registry.add("FITAGENT_LLM_URL", () -> "http://127.0.0.1:" + embedding.getAddress().getPort() + "/v1/chat/completions");
        registry.add("FITAGENT_LLM_API_KEY", () -> UUID.randomUUID().toString());
        registry.add("FITAGENT_ES_RAG_INDEX", () -> INDEX);
        registry.add("FITAGENT_EMBEDDING_MODEL", () -> "test-model");
        registry.add("FITAGENT_EMBEDDING_API_KEY", () -> "");
        registry.add("FITAGENT_EMBEDDING_URL", () -> "http://127.0.0.1:" + embedding.getAddress().getPort() + "/v1/embeddings");
    }

    /** 只删除本次测试的随机索引。 */
    @AfterEach
    void cleanup() {
        RestClient.create().delete().uri(esUrl + "/" + INDEX).retrieve().toBodilessEntity();
    }

    /** 关闭测试模型服务。 */
    @AfterAll
    static void close() {
        if (embedding != null) embedding.stop(0);
    }

    /** 通过真实数据库、ES、模拟向量端点验证全流程和跨账号访问控制。 */
    @Test
    void privateKnowledgeLifecycle() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new RagDocumentController(library)).build();
        var indexer = new RagIndexer(tasks, es, vectors, llm, config);
        String path = "/api/rag/documents";
        var file = new MockMultipartFile("file", "练习.md", "text/markdown", "# 深蹲\n重心放在全脚掌".getBytes(UTF_8));
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(multipart(path).file(new MockMultipartFile("file", "空.txt", "text/plain", new byte[0]))
                .sessionAttr("userId", 1L)).andExpect(status().isBadRequest());
        mvc.perform(multipart(path).file(new MockMultipartFile("file", "大.txt", "text/plain", new byte[5242881]))
                .sessionAttr("userId", 1L)).andExpect(status().isPayloadTooLarge());
        var response = mvc.perform(multipart(path).file(file).sessionAttr("userId", 1L).param("userId", "2"))
                .andExpect(status().isAccepted()).andReturn().getResponse();
        long id = json.readTree(response.getContentAsByteArray()).get("id").asLong();
        mvc.perform(multipart(path).file(file).sessionAttr("userId", 1L)).andExpect(status().isConflict());
        mvc.perform(get(path + "/" + id).sessionAttr("userId", 2L)).andExpect(status().isNotFound());
        mvc.perform(delete(path + "/" + id).sessionAttr("userId", 2L)).andExpect(status().isNotFound());
        mvc.perform(post(path + "/" + id + "/retry").sessionAttr("userId", 2L)).andExpect(status().isNotFound());
        assertThat(library.list(2)).isEmpty();
        assertThat(library.find(1, id).content()).startsWith("深蹲");
        tasks.reconcile(null);
        indexer.keywords();
        assertThat(search.search(1, "深蹲").mode()).isEqualTo("keyword");
        assertThat(search.search(1, "深蹲").chunks()).hasSize(1);
        assertThat(search.search(2, "深蹲").status()).isEqualTo("empty");
        tasks.reconcile(config.activeModel());
        tasks.finish(id, true, false);
        library.retry(1, id);
        indexer.embed();
        new RagIndexer(tasks, es, vectors, llm, config).embed();
        var result = search.search(1, "深蹲");
        assertThat(result.mode()).isEqualTo("hybrid");
        assertThat(result.chunks()).hasSize(1);
        assertThat(search.search(1, "无关").status()).isEqualTo("miss");
        assertThat(search.search(1, "站姿").chunks()).hasSize(1);
        assertThat(vectors.search(1, config.activeModel(), java.util.List.of(1d, 0d, 0d), .5, 10)).isEmpty();
        assertThat(rag.prepare(1, "站姿").messages().getLast().get("content")).contains("全脚掌");
        verifyStream();
        assertThat(docs.recent(2, 5)).isEmpty();
        assertThat(docs.recent(1, 5)).hasSize(1);
        assertThat(library.upload(2, file)).isNotEqualTo(id);
        indexer.keywords();
        indexer.embed();
        indexer.embed();
        assertThat(es.search(2, "深蹲", 10)).hasSize(1);
        assertThat(docs.sources(2, es.search(1, "深蹲", 10))).isEmpty();
        assertThat(search.search(2, "站姿").chunks()).hasSize(1);
        library.delete(1, id);
        assertThat(search.search(1, "深蹲").status()).isEqualTo("empty");
        indexer.keywords();
        assertThat(es.search(1, "深蹲", 10)).isEmpty();
        assertThat(search.search(2, "深蹲").chunks()).hasSize(1);
    }

    /** 从聊天入口验证引用编号、SSE 顺序及完整回答归档。 */
    private void verifyStream() throws Exception {
        var chat = new ChatApplicationService(mock(ShortTermMemory.class), mock(PreferenceWriter.class),
                mock(MemoryWriter.class), mock(ChatContextBuilder.class), rag);
        var controller = new ChatController(json, llm, chat, mock(AiRateLimitService.class));
        var request = new MockHttpServletRequest();
        request.getSession().setAttribute("userId", 1L);
        var body = controller.stream(json.createObjectNode().put("message", "深蹲").put("use_rag", true), request);
        var output = new ByteArrayOutputStream();
        body.getBody().writeTo(output);
        assertThat(output.toString(UTF_8)).containsSubsequence("event: rag_result", "hybrid", "练习.md",
                "重心放在全脚掌", "event: delta", "全脚掌 [1]", "event: done");
        assertThat(lastPrompt).contains("参考资料 1", "重心放在全脚掌");
        assertThat(docs.recent(1, 5).getFirst().question()).isEqualTo("深蹲");
        assertThat(docs.recent(1, 5).getFirst().answer()).isEqualTo("全脚掌 [1]");
    }
}
