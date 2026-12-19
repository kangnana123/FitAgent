package com.fitagent.mapper;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitagent.model.Rag.Chunk;
import com.fitagent.model.Rag.Task;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Repository;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Repository
public class RagEsMapper {
    private final RestClient client;
    private final ObjectMapper json;

    /** 配置本地索引地址和连接、读取时限。 */
    public RagEsMapper(ObjectMapper json, @Value("${FITAGENT_ES_URL}") String url,
                       @Value("${FITAGENT_ES_RAG_INDEX}") String index,
                       @Value("${FITAGENT_ES_CONNECT_TIMEOUT_MS}") int connect,
                       @Value("${FITAGENT_ES_READ_TIMEOUT_MS}") int read) {
        this.json = json;
        if (!index.matches("[a-z0-9][a-z0-9_-]*") || connect <= 0 || read <= 0) {
            throw new IllegalArgumentException("ES 索引名或超时无效");
        }
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connect);
        factory.setReadTimeout(read);
        client = RestClient.builder().requestFactory(factory).baseUrl(url + "/" + index).build();
    }

    /** 索引不存在时创建 CJK + BM25 映射，并通知后台从数据库补建。 */
    public boolean ensureIndex() {
        try {
            client.head().retrieve().toBodilessEntity();
            return false;
        } catch (HttpClientErrorException.NotFound missing) {
            client.put().contentType(MediaType.APPLICATION_JSON).body("""
                    {"settings":{"number_of_shards":1,"number_of_replicas":0},
                     "mappings":{"properties":{"userId":{"type":"long"},"documentId":{"type":"long"},
                     "content":{"type":"text","analyzer":"cjk","similarity":"BM25"}}}}
                    """).retrieve().toBodilessEntity();
            return true;
        }
    }

    /** 以 PostgreSQL 切片主键作为 ES 文档 ID，批量覆盖写入保证幂等。 */
    public void index(Task task, List<Chunk> chunks) {
        for (int start = 0; start < chunks.size(); start += 500) {
            int end = Math.min(start + 500, chunks.size());
            var body = new StringBuilder();
            for (Chunk chunk : chunks.subList(start, end)) {
                body.append("{\"index\":{\"_id\":\"").append(chunk.id()).append("\"}}\n");
                try {
                    body.append(json.writeValueAsString(Map.of("userId", task.userId(), "documentId", task.id(),
                            "content", chunk.content()))).append('\n');
                } catch (JsonProcessingException e) {
                    throw new IllegalStateException("索引编码失败");
                }
            }
            JsonNode result = client.post().uri("/_bulk?refresh=" + (end == chunks.size() ? "true" : "false"))
                    .contentType(MediaType.parseMediaType("application/x-ndjson"))
                    .body(body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8))
                    .retrieve().body(JsonNode.class);
            if (result == null || result.path("errors").asBoolean(true)) throw new IllegalStateException("索引写入失败");
        }
    }

    /** 检索时在 ES 侧过滤用户，仅取候选 ID 和排名。 */
    public List<Long> search(long user, String query, int limit) {
        var bool = Map.of("filter", Map.of("term", Map.of("userId", user)),
                "must", Map.of("match", Map.of("content", query)));
        JsonNode result = client.post().uri("/_search").body(Map.of("size", limit, "_source", false,
                "query", Map.of("bool", bool))).retrieve().body(JsonNode.class);
        if (result == null || !result.path("hits").path("hits").isArray() || result.path("timed_out").asBoolean()) {
            throw new IllegalStateException("索引检索失败");
        }
        List<Long> ids = new ArrayList<>();
        for (var hit : result.path("hits").path("hits")) ids.add(Long.parseLong(hit.path("_id").asText()));
        return ids;
    }

    /** 同时限定用户和文档，清除所有已写入的切片，包括中断的批次。 */
    public void delete(Task task) {
        client.post().uri("/_refresh").retrieve().toBodilessEntity();
        var filters = List.of(Map.of("term", Map.of("userId", task.userId())),
                Map.of("term", Map.of("documentId", task.id())));
        JsonNode result = client.post().uri("/_delete_by_query?refresh=true")
                .body(Map.of("query", Map.of("bool", Map.of("filter", filters)))).retrieve().body(JsonNode.class);
        if (result == null || result.path("timed_out").asBoolean() || !result.path("failures").isEmpty()) {
            throw new IllegalStateException("索引清理失败");
        }
    }
}
