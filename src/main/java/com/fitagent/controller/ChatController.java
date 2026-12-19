package com.fitagent.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fitagent.service.chat.ChatApplicationService;
import com.fitagent.service.llm.AiRateLimitService;
import com.fitagent.service.llm.LlmService;
import com.fitagent.service.llm.ModelStream;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;

@RestController
public class ChatController {
    private final ObjectMapper json;
    private final LlmService llm;
    private final ChatApplicationService chat;
    private final AiRateLimitService limits;

    /** 注入 JSON 编码器、模型服务、聊天业务服务和共享限流服务。 */
    public ChatController(ObjectMapper json, LlmService llm, ChatApplicationService chat, AiRateLimitService limits) {
        this.json = json;
        this.llm = llm;
        this.chat = chat;
        this.limits = limits;
    }

    /** POST /api/chat/stream，接收 Chat.vue 的 send() 请求，校验会话和消息后建立 SSE 响应。 */
    @PostMapping(value = "/api/chat/stream", consumes = "application/json")
    public ResponseEntity<StreamingResponseBody> stream(@RequestBody JsonNode request, HttpServletRequest httpRequest) {
        var session = httpRequest.getSession(false);
        if (session == null || !(session.getAttribute("userId") instanceof Number userId)) {
            throw new ChatFailure(401, "UNAUTHORIZED", "请先登录");
        }
        String message = request.path("message").textValue();
        if (message == null || message.codePoints().allMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c))) {
            throw new ChatFailure(400, "INVALID_REQUEST", "请输入有效消息");
        }

        limits.requireQuota(userId.longValue());
        List<Map<String, String>> messages;
        try {
            messages = chat.prepare(message);
        } catch (RuntimeException failure) {
            throw new ChatFailure(503, "MEMORY_UNAVAILABLE", "聊天记录暂时不可用");
        }
        try {
            ModelStream model = llm.openStream(messages);
            try {
                String first = model.next();
                if (first == null) throw new IOException();
                StreamingResponseBody body = output -> forward(model, first, output, message);
                return ResponseEntity.ok()
                        .contentType(new MediaType("text", "event-stream", UTF_8))
                        .header("Cache-Control", "no-cache, no-transform")
                        .header("X-Accel-Buffering", "no")
                        .body(body);
            } catch (IOException | RuntimeException e) {
                model.close();
                throw e;
            }
        } catch (IOException | RuntimeException e) {
            throw modelError(e);
        }
    }

    /** 逐段转发模型输出，仅在正常结束后归档完整回答并发送 done。 */
    private void forward(ModelStream model, String content, OutputStream output, String query) throws IOException {
        StringBuilder answer = new StringBuilder();
        try (model) {
            while (content != null) {
                answer.append(content);
                write(output, "delta", Map.of("content", content));
                try {
                    content = model.next();
                } catch (IOException | RuntimeException e) {
                    write(output, "error", modelError(e).body());
                    return;
                }
            }
            try {
                chat.complete(query, answer.toString());
            } catch (RuntimeException failure) {
                write(output, "error", Map.of("code", "MEMORY_UNAVAILABLE", "message", "回答归档失败"));
                return;
            }
            write(output, "done", Map.of());
        }
    }

    /** 将事件名和 JSON 数据编码为 SSE 帧并立即刷新到客户端。 */
    private void write(OutputStream output, String event, Object data) throws IOException {
        String frame = "event: " + event + "\ndata: " + json.writeValueAsString(data) + "\n\n";
        output.write(frame.getBytes(UTF_8));
        output.flush();
    }

    /** 将无法解析的请求体转换为参数错误。 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, String>> invalidRequest() {
        return handle(new ChatFailure(400, "INVALID_REQUEST", "请输入有效消息"));
    }

    /** 在 SSE 开始前按业务异常的状态码返回 JSON。 */
    @ExceptionHandler(ChatFailure.class)
    ResponseEntity<Map<String, String>> handle(ChatFailure failure) {
        return ResponseEntity.status(failure.status).contentType(MediaType.APPLICATION_JSON).body(failure.body());
    }

    /** 区分模型超时和其他上游调用失败。 */
    private ChatFailure modelError(Exception e) {
        return e instanceof SocketTimeoutException
                ? new ChatFailure(504, "LLM_TIMEOUT", "模型响应超时")
                : new ChatFailure(502, "LLM_UNAVAILABLE", "模型服务暂时不可用");
    }

    static final class ChatFailure extends RuntimeException {
        private final int status;
        private final String code;

        /** 记录聊天失败的 HTTP 状态、错误码和提示信息。 */
        ChatFailure(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }

        /** 生成 HTTP 错误响应与 SSE error 事件共用的数据。 */
        Map<String, String> body() {
            return Map.of("code", code, "message", getMessage());
        }
    }
}
