-- 凭证及手工分录模板的真实创建人稳定身份；原用户名不是可推定的身份映射。
-- 旧行及无用户主体保持NULL，不按用户名、当前成员或执行者回填。
-- DDL隐式提交；升级前核对来源结构、精确备份、停写和恢复条件，中断后保全现场。
ALTER TABLE `${tenant_code}_voucher`
    ADD COLUMN `creator_user_id` BIGINT NULL COMMENT '真实已核制单人稳定用户ID，历史未知及无用户主体保留NULL' AFTER `created_by`;

ALTER TABLE `${tenant_code}_voucher_entry_template`
    ADD COLUMN `creator_user_id` BIGINT NULL COMMENT '真实已核模板创建人稳定用户ID，历史未知及无用户主体保留NULL' AFTER `created_by`;
