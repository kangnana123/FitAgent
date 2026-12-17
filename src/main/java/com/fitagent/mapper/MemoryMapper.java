package com.fitagent.mapper;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitagent.model.ConversationMessage;
import com.fitagent.model.MemoryItem;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Repository
public class MemoryMapper {
    private final JdbcTemplate db;
    private final ObjectMapper json;

    /** 注入 PostgreSQL 访问和 JSON 字段转换组件。 */
    public MemoryMapper(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    /** 把聊天记录映射为带数据库编号的窗口消息。 */
    private ConversationMessage message(ResultSet row, int index) throws SQLException {
        return new ConversationMessage(row.getLong("id"), row.getString("role"),
                row.getString("content"), row.getString("stamp"));
    }

    /** 归档单条消息并返回数据库生成的编号和时间。 */
    public ConversationMessage archive(long user, String role, String content) {
        return db.queryForObject("""
                INSERT INTO chat_history(user_id, role, content) VALUES (?, ?, ?)
                RETURNING id, role, content, to_char(created_at,'HH24:MI:SS') AS stamp
                """, this::message, user, role, content);
    }

    /** 按时间正序返回最近的消息编号，供 Redis 窗口校验。 */
    public List<Long> recentIds(long user, int limit) {
        return db.queryForList("SELECT id FROM chat_history WHERE user_id=? ORDER BY id DESC LIMIT ?",
                Long.class, user, limit).reversed();
    }

    /** 查询最近的聊天记录并恢复对话顺序。 */
    public List<ConversationMessage> recent(long user, int limit) {
        return db.query("""
                SELECT id, role, content, to_char(created_at,'HH24:MI:SS') AS stamp
                FROM chat_history WHERE user_id=? ORDER BY id DESC LIMIT ?
                """, this::message, user, limit).reversed();
    }

    /** 读取指定账号的全部偏好键值。 */
    public Map<String, String> preferences(long user) {
        Map<String, String> data = new LinkedHashMap<>();
        db.query("SELECT preference_key, preference_value FROM preferences WHERE user_id=?",
                row -> { data.put(row.getString(1), row.getString(2)); }, user);
        return data;
    }

    /** 在同一事务内新增或覆盖当前账号的偏好。 */
    @Transactional
    public void savePreferences(long user, Map<String, String> data) {
        data.forEach((key, value) -> db.update("""
                INSERT INTO preferences(user_id, preference_key, preference_value) VALUES (?, ?, ?)
                ON CONFLICT(user_id, preference_key) DO UPDATE
                SET preference_value=excluded.preference_value, updated_at=CURRENT_TIMESTAMP
                """, user, key, value));
    }

    /** 按编号加载长期记忆并还原向量和标签。 */
    public List<MemoryItem> load(long user) {
        return db.query("SELECT * FROM long_term_memory WHERE user_id=? ORDER BY id", (row, index) -> {
            MemoryItem item = new MemoryItem();
            item.setId(row.getLong("id"));
            item.setUserId(user);
            item.setContent(row.getString("content"));
            item.setImportance(row.getDouble("importance"));
            item.setCategory(row.getString("category"));
            item.setSlotHint(row.getString("slot_hint"));
            item.setCreatedAt(row.getTimestamp("created_at").toLocalDateTime());
            item.setLastAccessed(row.getTimestamp("last_accessed").toLocalDateTime());
            try {
                String embedding = row.getString("embedding");
                if (embedding != null) item.setEmbedding(json.readValue(embedding, new TypeReference<List<Double>>() {}));
                item.setTags(json.readValue(row.getString("tags"), new TypeReference<List<String>>() {}));
            } catch (JsonProcessingException e) {
                throw new SQLException("记忆数据解析失败", e);
            }
            return item;
        }, user);
    }

    /** 将向量或标签编码为 JSON，保留数据库空值。 */
    private String encode(Object value) {
        try {
            return value == null ? null : json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("记忆序列化失败", e);
        }
    }

    /** 写入新记忆并返回主键供内存回填。 */
    public long insert(MemoryItem item) {
        return db.queryForObject("""
                INSERT INTO long_term_memory(user_id, content, importance, embedding, category, tags,
                    slot_hint, created_at, last_accessed) VALUES (?, ?, ?, ?::jsonb, ?, ?::jsonb, ?, ?, ?)
                RETURNING id
                """, Long.class, item.getUserId(), item.getContent(), item.getImportance(),
                encode(item.getEmbedding()), item.getCategory(), encode(item.getTags()), item.getSlotHint(),
                item.getCreatedAt(), item.getLastAccessed());
    }

    /** 按账号及主键同步已有记忆的内容和元数据。 */
    public void update(MemoryItem item) {
        db.update("""
                UPDATE long_term_memory SET content=?, importance=?, embedding=?::jsonb, category=?,
                    tags=?::jsonb, slot_hint=?, created_at=?, last_accessed=? WHERE user_id=? AND id=?
                """, item.getContent(), item.getImportance(), encode(item.getEmbedding()), item.getCategory(),
                encode(item.getTags()), item.getSlotHint(), item.getCreatedAt(), item.getLastAccessed(),
                item.getUserId(), item.getId());
    }

    /** 批量更新本次召回命中的最后访问时间。 */
    public void touch(long user, List<MemoryItem> hits) {
        if (hits.isEmpty()) return;
        db.batchUpdate("UPDATE long_term_memory SET last_accessed=? WHERE user_id=? AND id=?",
                hits.stream().map(i -> new Object[]{i.getLastAccessed(), user, i.getId()}).toList());
    }

    /** 在一个事务中删除淘汰项并更新整理后保留的记忆。 */
    @Transactional
    public void saveConsolidation(long user, List<Long> removed, List<MemoryItem> retained) {
        for (long id : removed) {
            db.update("DELETE FROM long_term_memory WHERE user_id=? AND id=?", user, id);
        }
        // 衰减也会改变未合并记录的重要性。
        retained.forEach(this::update);
    }
}
