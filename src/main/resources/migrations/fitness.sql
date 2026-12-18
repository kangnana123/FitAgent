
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
CREATE UNIQUE INDEX IF NOT EXISTS fitness_active ON fitness_analysis_task(media_id)
    WHERE status IN ('PENDING','RUNNING');
