CREATE INDEX IF NOT EXISTS chat_history_user_recent ON chat_history(user_id, id DESC);
CREATE INDEX IF NOT EXISTS long_term_user ON long_term_memory(user_id, id);
