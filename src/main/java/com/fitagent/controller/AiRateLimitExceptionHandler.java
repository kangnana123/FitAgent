package com.fitagent.controller;

import com.fitagent.service.llm.AiRateLimitService;
import org.redisson.client.RedisException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

@RestControllerAdvice(assignableTypes = {ChatController.class, FitnessAnalysisController.class})
class AiRateLimitExceptionHandler {
    /** 在建立 SSE 或提交分析前，统一告知客户端何时可以重试。 */
    @ExceptionHandler(AiRateLimitService.RateLimited.class)
    ResponseEntity<Map<String, Object>> limited(AiRateLimitService.RateLimited failure) {
        return ResponseEntity.status(429).contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(failure.retryAfterSeconds))
                .body(Map.of("code", "RATE_LIMITED", "message", failure.getMessage(),
                        "retryAfterSeconds", failure.retryAfterSeconds));
    }

    /** 限流脚本或手动重试依赖的 Redis 任务锁不可用时拒绝提交。 */
    @ExceptionHandler({AiRateLimitService.Unavailable.class, RedisException.class})
    ResponseEntity<Map<String, String>> unavailable() {
        return ResponseEntity.status(503).contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("code", "RATE_LIMIT_UNAVAILABLE", "message", "AI 请求暂不可用，请稍后重试"));
    }
}
