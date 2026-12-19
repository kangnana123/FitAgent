package com.fitagent.service.rag;

import com.fitagent.config.RagConfig;
import com.fitagent.mapper.*;
import com.fitagent.model.Rag.Result;
import com.fitagent.service.llm.LlmService;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.function.Supplier;

@Service
public class HybridSearchService {
    private final RagDocumentMapper documents;
    private final RagEsMapper es;
    private final RagVectorMapper vectors;
    private final LlmService llm;
    private final RagConfig config;

    /** 注入关键词、向量、权威正文和模型服务。 */
    public HybridSearchService(RagDocumentMapper documents, RagEsMapper es, RagVectorMapper vectors,
                               LlmService llm, RagConfig config) {
        this.documents = documents;
        this.es = es;
        this.vectors = vectors;
        this.llm = llm;
        this.config = config;
    }

    /** 只请求已经就绪的通道，区分未命中和所有通道均不可用。 */
    public Result search(long user, String query) {
        var channels = documents.channels(user);
        if (channels.empty()) return new Result("empty", "none", List.of());
        int limit = Math.max(10, config.topK() * 2);
        var keywords = channels.keywords() ? attempt(() -> es.search(user, query, limit)) : null;
        var semantic = channels.vectors() && config.activeModel() != null ? attempt(() -> {
            var vector = llm.embed(query);
            if (vector == null || vector.isEmpty() || vector.stream().allMatch(n -> n == 0)) return null;
            return vectors.search(user, config.activeModel(), vector, config.minSimilarity(), limit);
        }) : null;
        if (keywords == null && semantic == null) return new Result("unavailable", "none", List.of());
        String mode = keywords == null ? "vector" : semantic == null ? "keyword" : "hybrid";
        var ids = fuse(keywords, semantic, config.rrfK());
        var sources = documents.sources(user, ids);
        var hits = ids.stream().map(sources::get).filter(Objects::nonNull).limit(config.topK()).toList();
        return new Result(hits.isEmpty() ? "miss" : "hit", mode, hits);
    }

    /** 单通道故障返回 null，正常查询无结果时保留空列表。 */
    private List<Long> attempt(Supplier<List<Long>> search) {
        try {
            return search.get();
        } catch (RuntimeException ex) {
            LoggerFactory.getLogger(getClass()).warn("知识库单路检索不可用：{}", ex.getClass().getSimpleName());
            return null;
        }
    }

    /** 按切片 ID 累加倒数排名分，同分按主键稳定排序。 */
    static List<Long> fuse(List<Long> keywords, List<Long> semantic, int k) {
        Map<Long, Double> scores = new HashMap<>();
        for (var route : Arrays.asList(keywords, semantic)) {
            if (route == null) continue;
            int rank = 0;
            for (long id : route) scores.merge(id, 1.0 / ((double) k + ++rank), Double::sum);
        }
        return scores.keySet().stream().sorted(Comparator.<Long>comparingDouble(scores::get)
                .reversed().thenComparingLong(Long::longValue)).toList();
    }
}
