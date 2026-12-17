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

    /** 从环境配置读取对话模型地址、名称、密钥和超时。 */
    LlmConfig(@Value("${FITAGENT_LLM_URL}") URI url,
              @Value("${FITAGENT_LLM_MODEL}") String model,
              @Value("${FITAGENT_LLM_API_KEY:}") String apiKey,
              @Value("${FITAGENT_LLM_CONNECT_TIMEOUT_MS}") int connectTimeoutMs,
              @Value("${FITAGENT_LLM_READ_TIMEOUT_MS}") int readTimeoutMs) {
        this.url = url;
        this.model = model;
        this.apiKey = apiKey;
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
    }
}
