package com.fitagent.model;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 长期记忆项。
 *
 * <p>新增字段（与 Go domain/memory/longterm.Item 对齐，用于支持 LLM 分类
 * 与按类别召回）：</p>
 * <ul>
 *   <li>{@code category} —— 主类别；旧数据可含 identity / preference，默认 general</li>
 *   <li>{@code tags} —— 自由标签</li>
 *   <li>{@code slotHint} —— 提示装配器把这条记忆优先填到哪个 SlotKind</li>
 * </ul>
 *
 * <p>构造函数 {@code MemoryItem(int, String, double, List)} 保持向后兼容，
 * 新字段一律走 setter。</p>
 */
public class MemoryItem {
    private long id;
    private long userId;
    /** 读取所属用户编号。 */
    public long getUserId() { return userId; }
    /** 设置所属用户编号。 */
    public void setUserId(long userId) { this.userId = userId; }
    private String content;
    private double importance;
    private List<Double> embedding;
    private double score;
    private LocalDateTime createdAt;
    private LocalDateTime lastAccessed;

    /** 主类别，默认 general。 */
    private String category = "general";
    /** 自由标签 */
    private List<String> tags = new ArrayList<>();
    /** SlotKind 提示，可为空 */
    private String slotHint;

    /** 创建空条目供数据库恢复。 */
    public MemoryItem() {}
    /** 初始化新增记忆的内容、权重、向量和时间。 */
    public MemoryItem(long id, String content, double importance, List<Double> embedding) {
        this.id = id; this.content = content; this.importance = importance; this.embedding = embedding;
        this.createdAt = LocalDateTime.now(); this.lastAccessed = LocalDateTime.now();
    }

    /** 读取记忆主键。 */
    public long getId() { return id; }
    /** 设置记忆主键。 */
    public void setId(long id) { this.id = id; }
    /** 读取记忆正文。 */
    public String getContent() { return content; }
    /** 设置记忆正文。 */
    public void setContent(String content) { this.content = content; }
    /** 读取重要性权重。 */
    public double getImportance() { return importance; }
    /** 设置重要性权重。 */
    public void setImportance(double importance) { this.importance = importance; }
    /** 读取文本向量。 */
    public List<Double> getEmbedding() { return embedding; }
    /** 设置文本向量。 */
    public void setEmbedding(List<Double> embedding) { this.embedding = embedding; }
    /** 读取本次召回得分。 */
    public double getScore() { return score; }
    /** 设置本次召回得分。 */
    public void setScore(double score) { this.score = score; }
    /** 读取创建时间。 */
    public LocalDateTime getCreatedAt() { return createdAt; }
    /** 设置创建时间。 */
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    /** 读取最后访问时间。 */
    public LocalDateTime getLastAccessed() { return lastAccessed; }
    /** 设置最后访问时间。 */
    public void setLastAccessed(LocalDateTime lastAccessed) { this.lastAccessed = lastAccessed; }

    /** 读取记忆类别。 */
    public String getCategory() { return category; }
    /** 设置记忆类别。 */
    public void setCategory(String category) { this.category = category == null || category.isEmpty() ? "general" : category; }
    /** 读取关联标签。 */
    public List<String> getTags() { return tags; }
    /** 设置关联标签。 */
    public void setTags(List<String> tags) { this.tags = tags == null ? new ArrayList<>() : tags; }
    /** 读取上下文槽位提示。 */
    public String getSlotHint() { return slotHint; }
    /** 设置上下文槽位提示。 */
    public void setSlotHint(String slotHint) { this.slotHint = slotHint; }
}
