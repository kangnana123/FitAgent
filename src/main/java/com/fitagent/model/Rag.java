package com.fitagent.model;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/** 文档管理、索引任务及聊天引用共用的不可变数据。 */
public final class Rag {
    /** 限制类型容器实例化。 */
    private Rag() {}

    public record Page(Integer number, String text) {}
    public record Part(int ordinal, Integer page, String content) {}
    public record Document(long id, String filename, OffsetDateTime createdAt, int chunkCount,
                           String esStatus, String vectorStatus, String content) {}
    public record Task(long id, long userId) {}
    public record Chunk(long id, String content) {}
    public record Source(long documentId, String filename, int ordinal, Integer page, String content) {}
    public record Result(String status, String mode, List<Source> chunks) {}
    public record Turn(List<Map<String, String>> messages, Result result) {}
    public record History(String question, String answer) {}
}
