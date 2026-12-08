-- 模块02全局认证键结构；旧成员别名与公共身份资料均保留，不在DDL中猜测或合并历史身份。
-- 旧行没有可信映射时新列保持NULL；使用新认证入口前须逐身份核对原值、规范化版本和唯一性。
-- 缺少可信映射、完整来源或发生冲突时保全原行并停止受影响切换，不读取企业联系方式回填。
-- DDL隐式提交；同名未知对象、结构漂移或中断时停止，按精确备份及恢复流程处理。
ALTER TABLE `platform_identity_user`
    ADD COLUMN login_username VARBINARY(256) NULL COMMENT '已核实的全局用户名原UTF8字节，旧映射未知保持NULL',
    ADD COLUMN login_phone_key VARBINARY(80) NULL COMMENT '已核实的全局认证手机号规范化键，未设置或未知为NULL',
    ADD COLUMN login_email_key VARBINARY(2048) NULL COMMENT '已核实的全局认证邮箱规范化键，未设置或未知为NULL',
    ADD COLUMN login_normalization_version VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '已核实认证键规范化版本，未知为NULL',
    ADD UNIQUE KEY uk_global_login_username (login_username),
    ADD UNIQUE KEY uk_global_login_phone (login_phone_key),
    ADD UNIQUE KEY uk_global_login_email (login_email_key);
