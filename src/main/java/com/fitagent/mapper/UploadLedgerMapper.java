package com.fitagent.mapper;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class UploadLedgerMapper {
    private final JdbcTemplate db;

    /** 注入上传任务数据库访问模板。 */
    public UploadLedgerMapper(JdbcTemplate db) {
        this.db = db;
    }

    /** 预登记任务，确保即使 Redis 失效也能回收对象。 */
    public void begin(String id, long user, int count) {
        db.update("INSERT INTO media_uploads(upload_id,user_id,part_count) VALUES (?,?,?)", id, user, count);
    }

    /** 查询当前用户的完成凭据。 */
    public Long completed(String id, long user) {
        return db.queryForObject("SELECT max(media_id) FROM media_uploads WHERE upload_id=? AND user_id=?",
                Long.class, id, user);
    }

    /** 完成或放弃任务，标记为立即清理。 */
    public void close(String id, long user, Long media) {
        int rows = db.update("""
                UPDATE media_uploads SET media_id=?, cleanup_at=now()
                WHERE upload_id=? AND user_id=? AND media_id IS NULL
                """, media, id, user);
        if (rows != 1) throw new IllegalStateException("上传任务已结束");
    }

    /** 分批取得待回收的任务。 */
    public List<String> due() {
        return db.queryForList("""
                SELECT upload_id FROM media_uploads WHERE cleanup_at<=now() ORDER BY cleanup_at LIMIT 10
                """, String.class);
    }

    public record Task(boolean completed, int count) {}

    /** 获得锁后重新读取任务，避免并发重复回收。 */
    public Task task(String id) {
        return db.query("SELECT media_id, part_count FROM media_uploads WHERE upload_id=? AND cleanup_at<=now()",
                (rs, i) -> new Task(rs.getObject(1) != null, rs.getInt(2)), id).stream().findFirst().orElse(null);
    }

    /** 延迟活跃任务或失败任务的下次清理时间。 */
    public void defer(String id, int minutes) {
        db.update("UPDATE media_uploads SET cleanup_at=now()+? * interval '1 minute' WHERE upload_id=?", minutes, id);
    }

    /** 保留已完成凭据以支持重复合并。 */
    public void cleaned(String id, boolean completed) {
        db.update(completed ? "UPDATE media_uploads SET cleanup_at=NULL WHERE upload_id=?"
                : "DELETE FROM media_uploads WHERE upload_id=? AND media_id IS NULL", id);
    }
}
