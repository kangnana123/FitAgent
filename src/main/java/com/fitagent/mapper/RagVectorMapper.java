package com.fitagent.mapper;

import com.fitagent.model.Rag.Chunk;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class RagVectorMapper {
    private final JdbcTemplate db;

    /** 注入 pgvector 所在业务数据库。 */
    public RagVectorMapper(JdbcTemplate db) {
        this.db = db;
    }

    /** 只补齐缺失或模型不匹配的向量。 */
    public List<Chunk> missing(long document, String model) {
        return db.query("""
                SELECT id,content FROM rag_chunk WHERE document_id=?
                AND (embedding IS NULL OR embedding_model IS DISTINCT FROM ?) ORDER BY ordinal LIMIT 16
                """, (row, i) -> new Chunk(row.getLong(1), row.getString(2)), document, model);
    }

    /** 保存独立文本块的向量，删除后的任务不再继续。 */
    public boolean save(long chunk, String model, List<Double> vector) {
        return db.update("UPDATE rag_chunk SET embedding=?::vector,embedding_model=? WHERE id=?",
                vector.toString(), model, chunk) == 1;
    }

    /** 先按归属、模型和维度过滤，再计算余弦距离，避免混用不同向量空间。 */
    public List<Long> search(long user, String model, List<Double> vector, double threshold, int limit) {
        return db.queryForList("""
                WITH eligible AS MATERIALIZED (
                    SELECT c.id,c.embedding FROM rag_chunk c JOIN rag_document d ON d.id=c.document_id
                    WHERE d.user_id=? AND d.cleanup_at IS NULL AND d.vector_status='READY'
                    AND c.embedding_model=? AND vector_dims(c.embedding)=?
                )
                SELECT id FROM eligible WHERE embedding <=> ?::vector <= ?
                ORDER BY embedding <=> ?::vector,id LIMIT ?
                """, Long.class, user, model, vector.size(), vector.toString(), 1 - threshold, vector.toString(), limit);
    }
}
