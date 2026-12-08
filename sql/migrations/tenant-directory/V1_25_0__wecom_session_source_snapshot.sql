-- 企微会话保留签发时已核原来源；旧行未知，不从当前应用回填。
-- DDL隐式提交；来源结构或目标不符时停止，按实际备份与受控恢复条件处理。
ALTER TABLE `wecom_login_session`
    ADD COLUMN `source_corp_id` LONGBLOB NULL COMMENT '签发时原企微企业标识完整UTF8字节，旧会话未知为NULL' AFTER `application_reference`,
    ADD COLUMN `source_agent_id` LONGBLOB NULL COMMENT '签发时原企微应用标识完整UTF8字节，旧会话未知为NULL' AFTER `source_corp_id`,
    ADD COLUMN `source_identity_epoch` BINARY(16) NULL COMMENT '签发时原应用来源的非零代际，旧会话未知为NULL' AFTER `source_agent_id`;

-- 原尝试在外调前封存同一来源代际；旧尝试缺证为NULL，不补造领取事实。
ALTER TABLE `wecom_login_attempt`
    ADD COLUMN `source_identity_epoch` BINARY(16) NULL COMMENT '原尝试应用来源的非零代际，旧尝试未知为NULL' AFTER `application_reference`;
