-- 完成恢复时逐字重核原可信换码返回的绑定身份。旧证明缺证据时保留NULL。
ALTER TABLE identity_password_recovery_verification
    ADD COLUMN source_wx_user_id VARBINARY(512) NULL COMMENT '原企微绑定身份字节，旧证明为NULL' AFTER source_employee_id;
