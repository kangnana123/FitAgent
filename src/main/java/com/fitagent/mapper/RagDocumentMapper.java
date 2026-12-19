package com.fitagent.mapper;

import com.fitagent.model.Rag.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.*;

@Repository
public class RagDocumentMapper {
    private final JdbcTemplate db;
    private static final String FIELDS = "id, filename, created_at, chunk_count, es_status, vector_status";

    /** 注入业务数据库。 */
    public RagDocumentMapper(JdbcTemplate db) {
        this.db = db;
    }

    /** 同一账号相同正文仅入库一次，文档和切片一起提交。 */
    @Transactional
    public Long insert(long user, String name, String hash, String text, List<Part> parts, String model) {
        var ids = db.queryForList("""
                INSERT INTO rag_document(user_id,filename,content_hash,content,chunk_count,vector_status,vector_model)
                VALUES (?,?,?,?,?,?,?) ON CONFLICT (user_id,content_hash) DO NOTHING RETURNING id
                """, Long.class, user, name, hash, text, parts.size(), model == null ? "DISABLED" : "PENDING", model);
        if (ids.isEmpty()) return null;
        long id = ids.getFirst();
        db.batchUpdate("INSERT INTO rag_chunk(document_id,ordinal,page,content) VALUES (?,?,?,?)",
                parts, 256, (ps, part) -> {
                    ps.setLong(1, id);
                    ps.setInt(2, part.ordinal());
                    ps.setObject(3, part.page());
                    ps.setString(4, part.content());
                });
        return id;
    }

    /** 映射列表摘要和正文详情。 */
    private Document document(ResultSet row, int index) throws SQLException {
        return new Document(row.getLong("id"), row.getString("filename"),
                row.getObject("created_at", OffsetDateTime.class), row.getInt("chunk_count"),
                row.getString("es_status"), row.getString("vector_status"), row.getString("content"));
    }

    /** 列表不加载正文。 */
    public List<Document> list(long user) {
        return db.query("SELECT " + FIELDS + ", NULL AS content FROM rag_document " +
                "WHERE user_id=? AND cleanup_at IS NULL ORDER BY id DESC", this::document, user);
    }

    /** 仅预览当前账号未删除的文档。 */
    public Optional<Document> find(long user, long id) {
        return db.query("SELECT " + FIELDS + ", content FROM rag_document " +
                "WHERE user_id=? AND id=? AND cleanup_at IS NULL", this::document, user, id).stream().findFirst();
    }

    /** 清空正文与切片，仅留下 ES 清理所需的任务标记。 */
    @Transactional
    public boolean delete(long user, long id) {
        if (db.update("""
                UPDATE rag_document SET cleanup_at=now(),filename='',content='',content_hash=NULL
                WHERE user_id=? AND id=? AND cleanup_at IS NULL
                """, user, id) == 0) return false;
        db.update("DELETE FROM rag_chunk WHERE document_id=?", id);
        return true;
    }

    /** 只重排失败的索引通道。 */
    public boolean retry(long user, long id) {
        return db.update("""
                UPDATE rag_document SET es_status=CASE WHEN es_status='FAILED' THEN 'PENDING' ELSE es_status END,
                    vector_status=CASE WHEN vector_status='FAILED' THEN 'PENDING' ELSE vector_status END
                WHERE user_id=? AND id=? AND cleanup_at IS NULL
                """, user, id) == 1;
    }

    public record Channels(boolean empty, boolean keywords, boolean vectors) {}

    /** 判定是否存在文档及已完成的索引通道。 */
    public Channels channels(long user) {
        return db.queryForObject("""
                SELECT count(*)=0,bool_or(es_status='READY'),bool_or(vector_status='READY')
                FROM rag_document WHERE user_id=? AND cleanup_at IS NULL
                """, (row, i) -> new Channels(row.getBoolean(1), row.getBoolean(2), row.getBoolean(3)), user);
    }

    /** 对融合候选重新检查归属和状态，所有返回正文均来自数据库。 */
    public Map<Long, Source> sources(long user, List<Long> ids) {
        Map<Long, Source> found = new HashMap<>();
        if (ids.isEmpty()) return found;
        new NamedParameterJdbcTemplate(db).query("""
                SELECT c.id,d.id AS doc,d.filename,c.ordinal,c.page,c.content
                FROM rag_chunk c JOIN rag_document d ON c.document_id=d.id
                WHERE d.user_id=:user AND d.cleanup_at IS NULL AND c.id IN (:ids)
                    AND (d.es_status='READY' OR d.vector_status='READY')
                """, Map.of("user", user, "ids", ids), row -> {
            found.put(row.getLong("id"), new Source(row.getLong("doc"), row.getString("filename"),
                    row.getInt("ordinal"), row.getObject("page", Integer.class), row.getString("content")));
        });
        return found;
    }

    /** 按时间顺序恢复当前用户最近的完整私人问答。 */
    public List<History> recent(long user, int limit) {
        return db.query("SELECT question,answer FROM rag_chat_history WHERE user_id=? ORDER BY id DESC LIMIT ?",
                (row, i) -> new History(row.getString(1), row.getString(2)), user, limit).reversed();
    }

    /** 只有模型正常结束才写入一轮私人对话。 */
    public void archive(long user, String question, String answer) {
        db.update("INSERT INTO rag_chat_history(user_id,question,answer) VALUES (?,?,?)", user, question, answer);
    }
}
