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
    slot_hint varchar(64),
    created_at timestamp NOT NULL,
    last_accessed timestamp NOT NULL
);
