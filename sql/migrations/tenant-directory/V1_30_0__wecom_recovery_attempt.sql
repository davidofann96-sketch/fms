-- 原尝试用途保真扩容，并封存普通恢复与首次验证预算的实际来源。
-- 旧LOGIN行及旧尝试全部新列保留NULL；不根据当前账户、配置或预算补造历史。
ALTER TABLE `wecom_login_attempt`
    MODIFY COLUMN `purpose` VARBINARY(24) NOT NULL COMMENT '稳定用途代码LOGIN或PASSWORD_RECOVERY',
    ADD COLUMN `recovery_request_id` BIGINT NULL COMMENT '普通恢复原申请编号，旧尝试为NULL' AFTER `consumed_at`,
    ADD COLUMN `recovery_request_revision` BIGINT NULL COMMENT '签发时原申请修订，旧尝试为NULL' AFTER `recovery_request_id`,
    ADD COLUMN `recovery_target_user_id` BIGINT NULL COMMENT '原申请目标公共身份编号，旧尝试为NULL' AFTER `recovery_request_revision`,
    ADD COLUMN `first_verification_state` VARBINARY(16) NULL COMMENT '首次验证预算真实状态RESERVED、FAILED或CONSUMED，旧尝试为NULL' AFTER `recovery_target_user_id`,
    ADD COLUMN `first_verification_window_started_at_iso` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '已预留预算的真实窗口首次预留时刻，旧尝试为NULL' AFTER `first_verification_state`,
    ADD COLUMN `first_verification_window_revision` BIGINT NULL COMMENT '已预留预算的窗口修订，旧尝试为NULL' AFTER `first_verification_window_started_at_iso`;
