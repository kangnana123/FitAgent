-- 旧记录沿用当前权重，从迁移时刻开始增量衰减。
ALTER TABLE long_term_memory ADD COLUMN IF NOT EXISTS last_decayed_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP;
