-- 当前来源连续性专用代际，历史未知保留NULL，不推定旧会话或旧来源的连续性。
-- 旧对象由真实受控升级入口核对结构、停写与备份后执行，DDL中断需保全并按原步骤续行。
ALTER TABLE `${tenant_code}_wecom_config`
    ADD COLUMN `source_identity_epoch` BINARY(16) NULL COMMENT '当前应用身份专用非零代际；旧来源未知为NULL' AFTER `application_reference`;
