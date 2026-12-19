package com.fitagent.mapper;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpStatus.NOT_FOUND;

@Repository
public class FitnessAnalysisMapper {
    private final JdbcTemplate db;

    /** 使用现有 PostgreSQL 数据源。 */
    public FitnessAnalysisMapper(JdbcTemplate db) {
        this.db = db;
    }

    public record Task(long taskId, long mediaId, String status, String currentStage,
                       String stageName, int progress, String errorMessage, boolean downloadable) {}

    public record Job(long user, long media, String hash, String key) {}
    public record Submission(long id, boolean created) {}

    /** 在同一事务中串行检查内容和建单，提交后再发消息。 */
    @org.springframework.transaction.annotation.Transactional
    public Submission submit(long user, long media) {
        String hash = db.query("SELECT lower(md5) FROM media_files WHERE user_id=? AND id=?",
                (rs, i) -> rs.getString(1), user, media).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        if (!hash.matches("[0-9a-f]{32}")) hash = null;
        db.query("SELECT pg_advisory_xact_lock(hashtextextended(?,0))",
                (rs, i) -> true, user + ":" + (hash == null ? media : hash));
        Task prior = find(user, null, media);
        if (prior != null && !"FAILED".equals(prior.status())) return new Submission(prior.taskId(), false);
        Long id = db.queryForObject("""
                INSERT INTO fitness_analysis_task(user_id,media_id,content_md5) VALUES (?,?,?) RETURNING id
                """, Long.class, user, media, hash);
        return new Submission(id, true);
    }

    /** 消息仅携带任务号，视频路径由数据库提供。 */
    public Job pending(long id) {
        return db.query("""
                SELECT t.user_id,t.media_id,t.content_md5,m.object_key FROM fitness_analysis_task t
                JOIN media_files m ON m.id=t.media_id AND m.user_id=t.user_id
                WHERE t.id=? AND t.status='PENDING'
                """, (rs,i) -> new Job(rs.getLong(1),rs.getLong(2),rs.getString(3),rs.getString(4)), id)
                .stream().findFirst().orElse(null);
    }

    /** 仅领取待执行任务，返回本次实际执行序号。 */
    public Integer claim(long id) {
        return db.query("""
                UPDATE fitness_analysis_task SET status='RUNNING',attempts=attempts+1,updated_at=now()
                WHERE id=? AND status='PENDING' RETURNING attempts
                """, (rs,i) -> rs.getInt(1), id).stream().findFirst().orElse(null);
    }

    /** 允许 MQ 重投同一任务。 */
    public boolean retry(long id) {
        return db.update("""
                UPDATE fitness_analysis_task SET status='PENDING',stage_name='等待重试',updated_at=now()
                WHERE id=? AND status='RUNNING'
                """, id) == 1;
    }

    /** 未被消费的首发消息发送失败时允许用户重试。 */
    public void unsent(long id) {
        db.update("""
                UPDATE fitness_analysis_task SET status='FAILED',error_message='消息发送失败，请重试',
                finished_at=now(),updated_at=now() WHERE id=? AND status='PENDING' AND attempts=0
                """, id);
    }

    /** 查询当前用户指定任务或指定视频的最新任务，不返回存储路径。 */
    public Task find(long user, Long task, Long media) {
        String filter = task == null ? """
                EXISTS (SELECT 1 FROM media_files m WHERE m.id=? AND m.user_id=t.user_id
                  AND (m.id=t.media_id OR lower(m.md5)=t.content_md5))
                """ : "id=?";
        return db.query("""
                SELECT id,media_id,status,current_stage,stage_name,progress,error_message
                FROM fitness_analysis_task t WHERE user_id=? AND %s
                ORDER BY CASE WHEN status IN ('PENDING','RUNNING') THEN 0
                              WHEN status='SUCCESS' THEN 1 ELSE 2 END, id DESC LIMIT 1
                """.formatted(filter), (rs, i) -> new Task(rs.getLong(1), rs.getLong(2), rs.getString(3),
                rs.getString(4), rs.getString(5), rs.getInt(6), rs.getString(7), "SUCCESS".equals(rs.getString(3))),
                user, task == null ? media : task).stream().findFirst().orElse(null);
    }

    /** 单实例启动后中断的任务需要用户重新分析。 */
    public void interruptPending() {
        db.update("""
                UPDATE fitness_analysis_task SET status='FAILED',error_message='服务重启，请重新分析',
                finished_at=now(),updated_at=now() WHERE status IN ('PENDING','RUNNING')
                """);
    }

    /** 记录阶段，不保存可恢复的节点数据。 */
    public void stage(long id, String code, String name, int progress) {
        db.update("""
                UPDATE fitness_analysis_task SET status='RUNNING',current_stage=?,stage_name=?,progress=?,
                started_at=coalesce(started_at,now()),updated_at=now() WHERE id=? AND status='RUNNING'
                """, code, name, progress, id);
    }

    /** 原子提交最终 JSON 和已上传报告的位置。 */
    public void finish(long id, String json, String key) {
        db.update("""
                UPDATE fitness_analysis_task SET status='SUCCESS',current_stage='DONE',stage_name='分析完成',
                progress=100,result_json=?::jsonb,report_object_key=?,finished_at=now(),updated_at=now() WHERE id=? AND status='RUNNING'
                """, json, key, id);
    }

    /** 仅持久化可向用户展示的错误。 */
    public void fail(long id, String message) {
        db.update("""
                UPDATE fitness_analysis_task SET status='FAILED',error_message=?,finished_at=now(),updated_at=now()
                WHERE id=? AND status IN ('PENDING','RUNNING')
                """, message, id);
    }
}
