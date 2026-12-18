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

    /** 只允许读取当前用户已完成上传的对象。 */
    public String source(long user, long media) {
        return db.query("SELECT object_key FROM media_files WHERE user_id=? AND id=?",
                (rs, i) -> rs.getString(1), user, media).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
    }

    /** 依靠活动任务唯一索引防止并发重复投递。 */
    public Long create(long user, long media) {
        return db.query("INSERT INTO fitness_analysis_task(user_id,media_id) VALUES (?,?) ON CONFLICT DO NOTHING RETURNING id",
                (rs, i) -> rs.getLong(1), user, media).stream().findFirst().orElse(null);
    }

    /** 查询当前用户指定任务或指定视频的最新任务，不返回存储路径。 */
    public Task find(long user, Long task, Long media) {
        String filter = task == null ? "media_id" : "id";
        return db.query("""
                SELECT id,media_id,status,current_stage,stage_name,progress,error_message
                FROM fitness_analysis_task WHERE user_id=? AND %s=? ORDER BY id DESC LIMIT 1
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
                started_at=coalesce(started_at,now()),updated_at=now() WHERE id=?
                """, code, name, progress, id);
    }

    /** 原子提交最终 JSON 和已上传报告的位置。 */
    public void finish(long id, String json, String key) {
        db.update("""
                UPDATE fitness_analysis_task SET status='SUCCESS',current_stage='DONE',stage_name='分析完成',
                progress=100,result_json=?::jsonb,report_object_key=?,finished_at=now(),updated_at=now() WHERE id=?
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
