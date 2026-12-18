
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
