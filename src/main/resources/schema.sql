CREATE TABLE IF NOT EXISTS app_user (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    username      varchar(64) NOT NULL UNIQUE,
    password_hash text NOT NULL
);

CREATE TABLE IF NOT EXISTS chat_history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    role varchar(16) NOT NULL,
    content text NOT NULL,
    created_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS preferences (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    preference_key varchar(128) NOT NULL,
    preference_value text NOT NULL,
    updated_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(preference_key)
);

CREATE TABLE IF NOT EXISTS long_term_memory (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    content text NOT NULL,
    importance double precision NOT NULL,
    embedding jsonb,
    category varchar(32) NOT NULL,
    tags jsonb NOT NULL,
    created_at timestamp NOT NULL,
    last_decayed_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_accessed timestamp NOT NULL
);

CREATE TABLE IF NOT EXISTS media_files (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id bigint NOT NULL REFERENCES app_user(id),
    filename text NOT NULL,
    object_key text NOT NULL UNIQUE,
    size_bytes bigint NOT NULL,
    md5 char(32) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS media_uploads (
    upload_id varchar(36) PRIMARY KEY,
    user_id bigint NOT NULL REFERENCES app_user(id),
    part_count integer NOT NULL CHECK (part_count BETWEEN 1 AND 410),
    media_id bigint UNIQUE REFERENCES media_files(id),
    cleanup_at timestamptz DEFAULT now() + interval '25 hours',
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS media_upload_cleanup ON media_uploads(cleanup_at) WHERE cleanup_at IS NOT NULL;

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

-- PostgreSQL 是私人知识库的权威数据源，扩展由数据库管理员预先启用。
CREATE TABLE IF NOT EXISTS rag_document (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id bigint NOT NULL REFERENCES app_user(id),
    filename text NOT NULL,
    content_hash char(64),
    content text NOT NULL,
    chunk_count integer NOT NULL,
    es_status text NOT NULL DEFAULT 'PENDING',
    vector_status text NOT NULL DEFAULT 'DISABLED',
    vector_model text,
    cleanup_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE(user_id, content_hash)
);
CREATE INDEX IF NOT EXISTS rag_owner ON rag_document(user_id, id DESC) WHERE cleanup_at IS NULL;

CREATE TABLE IF NOT EXISTS rag_chunk (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    document_id bigint NOT NULL REFERENCES rag_document(id) ON DELETE CASCADE,
    ordinal integer NOT NULL,
    page integer,
    content text NOT NULL,
    embedding vector,
    embedding_model text,
    UNIQUE(document_id, ordinal)
);

CREATE TABLE IF NOT EXISTS rag_chat_history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id bigint NOT NULL REFERENCES app_user(id),
    question text NOT NULL,
    answer text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS rag_history_owner ON rag_chat_history(user_id, id DESC);
