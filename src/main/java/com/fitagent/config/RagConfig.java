package com.fitagent.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public record RagConfig(
        @Value("${FITAGENT_RAG_CHUNK_SIZE}") int size,
        @Value("${FITAGENT_RAG_CHUNK_OVERLAP}") int overlap,
        @Value("${FITAGENT_RAG_TOP_K}") int topK,
        @Value("${FITAGENT_RAG_RRF_K}") int rrfK,
        @Value("${FITAGENT_RAG_MIN_SIMILARITY}") double minSimilarity,
        @Value("${FITAGENT_EMBEDDING_URL}") String embeddingUrl,
        @Value("${FITAGENT_EMBEDDING_MODEL}") String model) {
    /** 防止切片无法前进、排名参数越界或相似度阈值无效。 */
    public RagConfig {
        if (size <= overlap || overlap < 0 || topK < 1 || topK > 5000 || rrfK < 1
                || !Double.isFinite(minSimilarity) || Math.abs(minSimilarity) > 1) {
            throw new IllegalArgumentException("RAG 切片或检索参数无效");
        }
    }

    /** 仅在地址和模型均配置时启用语义检索。 */
    public String activeModel() {
        return embeddingUrl.isBlank() || model.isBlank() ? null : model;
    }
}
