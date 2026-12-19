package com.fitagent.service.fitness;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;

@Service
public class FitnessAlgorithmService {
    private final String base;
    private final String token;
    private final Duration timeout;
    private final HttpClient client;
    private final ObjectMapper json;

    /** 配置内部算法接口的连接和调用超时。 */
    public FitnessAlgorithmService(ObjectMapper json, @Value("${FITAGENT_FITNESS_API_URL}") String base,
            @Value("${FITAGENT_FITNESS_SERVICE_TOKEN}") String token,
            @Value("${FITAGENT_FITNESS_CONNECT_TIMEOUT_MS}") long connect,
            @Value("${FITAGENT_FITNESS_READ_TIMEOUT_MS}") long read) {
        this.json = json;
        this.base = base;
        this.token = token;
        timeout = Duration.ofMillis(read);
        client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofMillis(connect)).build();
    }

    /** 将已鉴权的对象路径传给 Python，不经 Java 转发视频内容。 */
    public JsonNode call(String endpoint, ObjectNode source, ObjectNode params) throws Exception {
        ObjectNode body = source.deepCopy();
        body.setAll(params);
        var request = HttpRequest.newBuilder(URI.create(base + "/api/v1/" + endpoint)).timeout(timeout).header("X-Fitness-Token", token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();
        return send(request);
    }

    /** 请求释放任务私有的临时视频和拼图。 */
    public void cleanup(long id) throws Exception {
        send(HttpRequest.newBuilder(URI.create(base + "/api/v1/tasks/" + id)).timeout(timeout).header("X-Fitness-Token", token).DELETE().build());
    }

    /** 统一检查响应，不传播上游错误正文。 */
    private JsonNode send(HttpRequest request) throws Exception {
        var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() >= 400 && response.statusCode() < 500
                && response.statusCode() != 408 && response.statusCode() != 429) {
            throw new FitnessWorkflow.Failure("视频或分析参数无效", true);
        }
        if (response.statusCode() != 200) throw new IOException("algorithm " + response.statusCode());
        return json.readTree(response.body());
    }
}
