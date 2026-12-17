package com.fitagent.service.memory;

import java.util.List;

/**
 * 长期记忆过滤条件。所有字段为可选（null = 不限制）。
 *
 * <p>对应 Go domain/memory/longterm.Filter，用于支持按 category / tags / age 召回。</p>
 *
 * 典型用法：
 * <pre>
 *   // 只召回身份/偏好类记忆
 *   ltm.recallByFilter(query, emb, LongTermFilter.builder()
 *           .categories(List.of("identity", "preference"))
 *           .topK(5)
 *           .build());
 * </pre>
 */
public class LongTermFilter {
    /** 允许的 category 列表，null = 全部 */
    public List<String> categories;
    /** 必须命中的 tag 列表（AND 关系），null = 不限 */
    public List<String> requiredTags;
    /** 最低相似度（默认 0.4） */
    public Double minScore;
    /** topK，默认 5 */
    public Integer topK;
    /** 最大年龄（小时），null = 不限 */
    public Integer maxAgeHours;

    /** 创建长期记忆筛选条件构建器。 */
    public static Builder builder() { return new Builder(); }

    public static class Builder {
        private final LongTermFilter f = new LongTermFilter();
        /** 限定可召回的记忆类别。 */
        public Builder categories(List<String> v) { f.categories = v; return this; }
        /** 要求候选记忆同时包含指定标签。 */
        public Builder requiredTags(List<String> v) { f.requiredTags = v; return this; }
        /** 设置最低综合得分。 */
        public Builder minScore(double v) { f.minScore = v; return this; }
        /** 设置最多返回的条目数。 */
        public Builder topK(int v) { f.topK = v; return this; }
        /** 限制记忆创建至今的小时数。 */
        public Builder maxAgeHours(int v) { f.maxAgeHours = v; return this; }
        /** 返回组装好的筛选条件。 */
        public LongTermFilter build() { return f; }
    }
}
