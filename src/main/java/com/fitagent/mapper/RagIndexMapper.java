package com.fitagent.mapper;

import com.fitagent.model.Rag.Chunk;
import com.fitagent.model.Rag.Task;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class RagIndexMapper {
    private final JdbcTemplate db;

    /** 注入持久化索引任务表。 */
    public RagIndexMapper(JdbcTemplate db) {
        this.db = db;
    }

    /** 启动时为首次配置或切换模型的存量文档安排增量补建。 */
    public void reconcile(String model) {
        db.update("""
                UPDATE rag_document SET vector_model=?,vector_status=?
                WHERE cleanup_at IS NULL AND vector_model IS DISTINCT FROM ?::text
                """, model, model == null ? "DISABLED" : "PENDING", model);
    }

    /** 索引重建时从 PostgreSQL 恢复所有有效文档。 */
    public void rebuildKeywords() {
        db.update("UPDATE rag_document SET es_status='PENDING' WHERE cleanup_at IS NULL");
    }

    /** 单实例后台任务按通道顺序读取，完成前保留 PENDING 以便重启续建。 */
    public Optional<Task> next(String channel) {
        String predicate = switch (channel) {
            case "es" -> "cleanup_at IS NULL AND es_status='PENDING'";
            case "vector" -> "cleanup_at IS NULL AND vector_status='PENDING'";
            case "cleanup" -> "cleanup_at<=now()";
            default -> throw new IllegalArgumentException();
        };
        return db.query("SELECT id,user_id FROM rag_document WHERE " + predicate + " ORDER BY id LIMIT 1",
                (row, i) -> new Task(row.getLong(1), row.getLong(2))).stream().findFirst();
    }

    /** 加载待写入 ES 的文本块。 */
    public List<Chunk> chunks(long id) {
        return db.query("SELECT id,content FROM rag_chunk WHERE document_id=? ORDER BY ordinal",
                (row, i) -> new Chunk(row.getLong(1), row.getString(2)), id);
    }

    /** 独立更新两路索引，避免已删除任务重新生效。 */
    public void finish(long id, boolean vector, boolean success) {
        String column = vector ? "vector_status" : "es_status";
        db.update("UPDATE rag_document SET " + column + "=? WHERE id=? AND cleanup_at IS NULL",
                success ? "READY" : "FAILED", id);
    }

    /** 删除已清理的任务标记，失败时延迟一分钟再次清理。 */
    public void cleaned(long id, boolean success) {
        db.update(success ? "DELETE FROM rag_document WHERE id=? AND cleanup_at IS NOT NULL" :
                "UPDATE rag_document SET cleanup_at=now()+interval '1 minute' WHERE id=? AND cleanup_at IS NOT NULL", id);
    }
}
