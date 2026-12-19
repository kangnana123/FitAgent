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
                       String stageName, int progress, String errorMessage, boolean downloadable, boolean canRetry) {}

    public record Job(long user, long media, String hash, String key, int attempt) {}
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

    /** 持有任务锁后领取任务，重投时也能接回上次写库失败遗留的 RUNNING。 */
    public Job claim(long id) {
        return db.query("""
                UPDATE fitness_analysis_task t SET status='RUNNING',updated_at=now(),cleanup_at=now()
                FROM media_files m WHERE m.id=t.media_id AND m.user_id=t.user_id
                  AND t.id=? AND t.status IN ('PENDING','RUNNING')
                RETURNING t.user_id,t.media_id,t.content_md5,m.object_key,t.attempts+1
                """, (rs,i) -> new Job(rs.getLong(1),rs.getLong(2),rs.getString(3),rs.getString(4),rs.getInt(5)), id)
                .stream().findFirst().orElse(null);
    }

    /** 允许 MQ 重投同一任务。 */
    public boolean retry(long id) {
        return db.update("""
                UPDATE fitness_analysis_task SET status='PENDING',stage_name='等待重试',attempts=attempts+1,updated_at=now()
                WHERE id=? AND status='RUNNING'
                """, id) == 1;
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
                ORDER BY CASE WHEN status IN ('PENDING','RUNNING','PAUSED') THEN 0
                              WHEN status='SUCCESS' THEN 1 ELSE 2 END, id DESC LIMIT 1
                """.formatted(filter), (rs, i) -> new Task(rs.getLong(1), rs.getLong(2), rs.getString(3),
                rs.getString(4), rs.getString(5), rs.getInt(6), rs.getString(7), "SUCCESS".equals(rs.getString(3)),
                "FAILED".equals(rs.getString(3)) && "RETRYABLE".equals(rs.getString(4))),
                user, task == null ? media : task).stream().findFirst().orElse(null);
    }

    /** 单实例启动时恢复中断任务，不唤醒暂停任务。 */
    public java.util.List<Long> recover() {
        db.update("UPDATE fitness_analysis_task SET status='PENDING',updated_at=now() WHERE status='RUNNING'");
        return db.queryForList("SELECT id FROM fitness_analysis_task WHERE status='PENDING' ORDER BY id", Long.class);
    }

    /** 直接暂停本人正在运行的任务，允许已开始的节点提交结果。 */
    public boolean pause(long user, long id) {
        return db.update("""
                UPDATE fitness_analysis_task SET status='PAUSED',updated_at=now()
                WHERE user_id=? AND id=? AND status='RUNNING'
                """, user, id) == 1;
    }

    /** 在任务锁内校验原状态，只有手动重试开启新一轮失败计数。 */
    public boolean enqueue(long user, long id, boolean retry) {
        return db.update("""
                UPDATE fitness_analysis_task SET status='PENDING',finished_at=null,error_message=null,
                    attempts=CASE WHEN ? THEN 0 ELSE attempts END,stage_name='等待执行',updated_at=now()
                WHERE user_id=? AND id=? AND status=? AND (NOT ? OR current_stage='RETRYABLE')
                """, retry, user, id, retry ? "FAILED" : "PAUSED", retry) == 1;
    }

    /** 未确认投递时保留快照。首发的迟到错误不能覆盖消费端已经安排的重试。 */
    public void sendFailed(long id, boolean firstSend) {
        db.update("""
                UPDATE fitness_analysis_task SET status='FAILED',current_stage='RETRYABLE',
                    error_message='投递失败，请重试',finished_at=now(),updated_at=now()
                WHERE id=? AND status='PENDING' AND (NOT ? OR attempts=0)
                """, id, firstSend);
    }

    /** 获取当前任务的私有快照，首次执行返回空值。 */
    public String checkpoint(long id) {
        return db.queryForObject("SELECT checkpoint_json::text FROM fitness_analysis_task WHERE id=?", String.class, id);
    }

    /** 分批回收已停止任务的缓存，包含上次中断或清理失败的任务。 */
    public java.util.List<Long> dueForCleanup() {
        return db.queryForList("""
                SELECT id FROM fitness_analysis_task WHERE cleanup_at<=now()
                  AND status IN ('PAUSED','FAILED','SUCCESS') ORDER BY cleanup_at,id LIMIT 20
                """, Long.class);
    }

    /** 拿到任务锁后重新确认未恢复执行，清理失败时延迟再试。 */
    public boolean beginCleanup(long id) {
        return db.update("""
                UPDATE fitness_analysis_task SET cleanup_at=now()+interval '10 minutes'
                WHERE id=? AND cleanup_at<=now() AND status IN ('PAUSED','FAILED','SUCCESS')
                """, id) == 1;
    }

    /** 仅在 Python 确认清理成功后取消后续清理。 */
    public void cleaned(long id) {
        db.update("UPDATE fitness_analysis_task SET cleanup_at=null WHERE id=?", id);
    }

    /** 提交整个节点，返回是否仍可继续，不能覆盖并发暂停。 */
    public boolean saveCheckpoint(long id, String json, int progress) {
        return db.query("""
                UPDATE fitness_analysis_task SET checkpoint_json=?::jsonb,progress=?,updated_at=now()
                WHERE id=? AND status IN ('RUNNING','PAUSED') RETURNING status
                """, (rs,i) -> "RUNNING".equals(rs.getString(1)), json, progress, id)
                .stream().findFirst().orElse(false);
    }

    /** 仅在运行中进入下一节点。 */
    public boolean stage(long id, String code, String name, int progress) {
        return db.update("""
                UPDATE fitness_analysis_task SET status='RUNNING',current_stage=?,stage_name=?,progress=?,
                started_at=coalesce(started_at,now()),updated_at=now() WHERE id=? AND status='RUNNING'
                """, code, name, progress, id) == 1;
    }

    /** 原子提交最终 JSON 和已上传报告的位置。 */
    public boolean finish(long id, String json, String key) {
        return db.update("""
                UPDATE fitness_analysis_task SET status='SUCCESS',current_stage='DONE',stage_name='分析完成',
                progress=100,checkpoint_json=null,result_json=?::jsonb,report_object_key=?,finished_at=now(),updated_at=now() WHERE id=? AND status IN ('RUNNING','PAUSED')
                """, json, key, id) == 1;
    }

    /** 永久失败清空快照，临时失败耗尽保留快照；暂停优先。 */
    public boolean fail(long id, String message, boolean permanent) {
        return db.update("""
                UPDATE fitness_analysis_task SET status='FAILED',error_message=?,finished_at=now(),updated_at=now(),
                    current_stage=CASE WHEN ? THEN 'INVALID' ELSE 'RETRYABLE' END,
                    attempts=CASE WHEN ? THEN attempts ELSE attempts+1 END,
                    checkpoint_json=CASE WHEN ? THEN NULL ELSE checkpoint_json END
                WHERE id=? AND status='RUNNING'
                """, message, permanent, permanent, permanent, id) == 1;
    }
}
