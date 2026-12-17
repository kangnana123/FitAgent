-- 旧版表仅执行一次。迁移前停止旧后端，防止并发访问旧结构。
BEGIN;
LOCK TABLE chat_history, preferences, long_term_memory IN ACCESS EXCLUSIVE MODE;
DO $$
BEGIN
    IF (SELECT count(*) FROM (
        SELECT user_id FROM chat_history
        UNION SELECT user_id FROM preferences
        UNION SELECT user_id FROM long_term_memory
    ) AS owners) > 1 THEN
        RAISE EXCEPTION '检测到多个记忆所有者，请先选择要保留的账号';
    END IF;
END $$;
ALTER TABLE chat_history DROP COLUMN user_id;
ALTER TABLE preferences DROP COLUMN user_id, ADD UNIQUE (preference_key);
ALTER TABLE long_term_memory DROP COLUMN user_id;
COMMIT;
