package com.fitagent.service.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.ProtocolException;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.UTF_8;

public final class ModelStream implements AutoCloseable {
    private final ObjectMapper json;
    private final HttpURLConnection connection;
    private final BufferedReader reader;
    private final Runnable releasePermit;
    private final AtomicBoolean closed = new AtomicBoolean();
    private String first;

    /** 发起模型流式请求并检查上游 HTTP 状态。 */
    ModelStream(ObjectMapper json, LlmConfig config, List<?> messages, Runnable releasePermit) throws IOException {
        if (config.apiKey.isBlank()) throw new ProtocolException();
        this.json = json;
        this.releasePermit = releasePermit;
        connection = (HttpURLConnection) config.url.toURL().openConnection();
        try {
            connection.setConnectTimeout(config.connectTimeoutMs);
            connection.setReadTimeout(config.readTimeoutMs);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Authorization", "Bearer " + config.apiKey);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept", "text/event-stream");
            connection.setDoOutput(true);
            byte[] body = json.writeValueAsBytes(Map.of(
                    "model", config.model,
                    "messages", messages,
                    "stream", true));
            connection.setFixedLengthStreamingMode(body.length);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(body);
            }
            int status = connection.getResponseCode();
            if (status == 408 || status == 504) throw new SocketTimeoutException();
            if (status == 429 || status >= 500 || status == -1) throw new IOException();
            if (status != 200) throw new ProtocolException();
            reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), UTF_8.newDecoder()));
            // 首段交给调用方之前仍可安全重试，交付后绝不重放已输出的内容。
            first = readContent();
            if (first == null) throw new EOFException();
        } catch (IOException | RuntimeException | Error e) {
            connection.disconnect();
            throw e;
        }
    }

    // Only an explicit [DONE] terminates a successful stream.
    /** 读取下一个非空文本片段，仅在收到 [DONE] 时返回空值。 */
    public String next() throws IOException {
        if (first == null) return readContent();
        String content = first;
        first = null;
        return content;
    }

    /** 跳过非文本事件，解析模型的下一段有效输出。 */
    private String readContent() throws IOException {
        while (true) {
            String data = readEvent();
            if ("[DONE]".equals(data)) return null;
            JsonNode chunk = json.readTree(data);
            if (chunk.hasNonNull("error")) throw new IOException();
            JsonNode choices = chunk.path("choices");
            if (chunk.hasNonNull("usage") && (choices.isMissingNode() || choices.isArray() && choices.isEmpty())) {
                continue;
            }
            JsonNode choice = choices.path(0);
            JsonNode delta = choice.path("delta");
            if (!delta.isObject() && !choice.hasNonNull("finish_reason")) throw new IOException();
            JsonNode content = delta.path("content");
            if (content.isMissingNode() || content.isNull()) continue;
            if (!content.isTextual()) throw new IOException();
            if (!content.textValue().isEmpty()) return content.textValue();
        }
    }

    /** 拼接同一 SSE 事件的 data 行，断流时抛出异常。 */
    private String readEvent() throws IOException {
        StringBuilder data = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.isEmpty() && !data.isEmpty()) return data.toString().strip();
            if (line.startsWith("event:") && line.substring(6).strip().equals("error")) throw new IOException();
            if (line.startsWith("data:")) {
                data.append(line.substring(5)).append('\n');
            }
        }
        throw new EOFException();
    }

    /** 关闭响应读取器和上游连接，正常关闭与异步清理并发时只归还一次许可证。 */
    @Override
    public void close() throws IOException {
        if (!closed.compareAndSet(false, true)) return;
        try {
            try {
                reader.close();
            } finally {
                connection.disconnect();
            }
        } finally {
            releasePermit.run();
        }
    }
}
