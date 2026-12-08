-- 公共身份失败锁修订：已有身份从1起算，保留其失败次数和锁定期限。
ALTER TABLE platform_identity_user
    ADD COLUMN login_lock_revision BIGINT NOT NULL DEFAULT 1 COMMENT '口令失败次数或锁定期限实际变化时推进的修订号';
