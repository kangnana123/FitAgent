package com.fitagent.service.llm;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;

@Component
final class LlmConfig {
    final URI url;
    final String model;
    final String apiKey;
    final int connectTimeoutMs;
    final int readTimeoutMs;
    final int maxConcurrency;
    final int permitTimeoutMs;
    final int maxRetries;
    final int retryInitialDelayMs;

    /** 从环境配置读取对话模型地址、名称、密钥和超时。 */
    LlmConfig(@Value("${FITAGENT_LLM_URL}") URI url,
              @Value("${FITAGENT_LLM_MODEL}") String model,
              @Value("${FITAGENT_LLM_API_KEY:}") String apiKey,
              @Value("${FITAGENT_LLM_CONNECT_TIMEOUT_MS}") int connectTimeoutMs,
              @Value("${FITAGENT_LLM_READ_TIMEOUT_MS}") int readTimeoutMs,
              @Value("${FITAGENT_LLM_MAX_CONCURRENCY}") int maxConcurrency,
              @Value("${FITAGENT_LLM_PERMIT_TIMEOUT_MS}") int permitTimeoutMs,
              @Value("${FITAGENT_LLM_MAX_RETRIES}") int maxRetries,
              @Value("${FITAGENT_LLM_RETRY_INITIAL_DELAY_MS}") int retryInitialDelayMs) {
        if (maxConcurrency <= 0 || permitTimeoutMs <= 0) {
            throw new IllegalArgumentException("模型并发上限和许可证等待时间必须为正整数");
        }
        if (maxRetries < 0 || maxRetries > 3 || retryInitialDelayMs <= 0) {
            throw new IllegalArgumentException("模型重试次数必须为 0 至 3，首次退避时间必须为正整数");
        }
        this.url = url;
        this.model = model;
        this.apiKey = apiKey;
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
        this.maxConcurrency = maxConcurrency;
        this.permitTimeoutMs = permitTimeoutMs;
        this.maxRetries = maxRetries;
        this.retryInitialDelayMs = retryInitialDelayMs;
    }
}
