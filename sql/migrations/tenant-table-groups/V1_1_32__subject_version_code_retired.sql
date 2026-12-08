-- 为企业科目版本身份增加占码标记，存量行默认0，保留原码、原字段及主键。
-- 固定升级入口绑定备份和同一计划；中断后由 ResumeSubjectCodeRetired 核对现存结构与步骤接续。
ALTER TABLE `${tenant_code}_accounting_subject_version`
    ADD COLUMN code_retired TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '版本码占用状态：0为业务身份，1为合法删除后保留原码';
