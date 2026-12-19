
CREATE TABLE IF NOT EXISTS fitness_analysis_task (
    id bigserial PRIMARY KEY,
    user_id bigint NOT NULL REFERENCES app_user(id),
    media_id bigint NOT NULL REFERENCES media_files(id) ON DELETE CASCADE,
    status text NOT NULL DEFAULT 'PENDING',
    current_stage text NOT NULL DEFAULT 'WAITING',
    stage_name text NOT NULL DEFAULT '等待执行',
    progress integer NOT NULL DEFAULT 0,
    result_json jsonb,
    report_object_key text,
    error_message text,
    created_at timestamptz NOT NULL DEFAULT now(),
    started_at timestamptz,
    finished_at timestamptz,
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS fitness_recent ON fitness_analysis_task(user_id, media_id, id DESC);
ALTER TABLE fitness_analysis_task ADD COLUMN IF NOT EXISTS attempts integer NOT NULL DEFAULT 0;
-- 旧版领取时计数，RUNNING 多计了一次未完成的执行。随首次加列原子迁移，重启不重复扣减。
DO 'BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid=''fitness_analysis_task''::regclass
                   AND attname=''checkpoint_json'' AND NOT attisdropped) THEN
        ALTER TABLE fitness_analysis_task ADD COLUMN checkpoint_json jsonb;
        UPDATE fitness_analysis_task SET attempts=attempts-1 WHERE status=''RUNNING'' AND attempts>0;
    END IF;
END';
ALTER TABLE fitness_analysis_task ADD COLUMN IF NOT EXISTS cleanup_at timestamptz DEFAULT now();
CREATE UNIQUE INDEX IF NOT EXISTS fitness_active_v2 ON fitness_analysis_task(media_id)
    WHERE status IN ('PENDING','RUNNING','PAUSED');
DROP INDEX IF EXISTS fitness_active;

ALTER TABLE fitness_analysis_task ADD COLUMN IF NOT EXISTS content_md5 text;
UPDATE fitness_analysis_task t SET content_md5=lower(m.md5)
FROM media_files m WHERE m.id=t.media_id AND t.content_md5 IS NULL
    AND m.md5 ~ '^[a-fA-F0-9]{32}$'
    AND t.status NOT IN ('PENDING','RUNNING','PAUSED');
CREATE UNIQUE INDEX IF NOT EXISTS fitness_active_content_v2 ON fitness_analysis_task(user_id,content_md5)
    WHERE status IN ('PENDING','RUNNING','PAUSED');
DROP INDEX IF EXISTS fitness_active_content;
CREATE INDEX IF NOT EXISTS fitness_content_history ON fitness_analysis_task(user_id,content_md5,id DESC);
