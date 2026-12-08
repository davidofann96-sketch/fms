-- 仅为已登记企业的逻辑科目版本增加全局生命周期，不改变年度关系。
-- 具名升级入口校验原生结构，随后在登记迁移版本的同一事务中只回填有启用依据的空值。
-- 结构写入后中断时，持原计划和日志由 ResumeSubjectLifecycle 接续；仍不能接续时按原备份恢复流程处理。
ALTER TABLE `${tenant_code}_accounting_subject_version`
    ADD COLUMN lifecycle_status VARCHAR(16) NULL COMMENT '全局生命周期 DRAFT、ACTIVE、ARCHIVED，旧状态待核为NULL';
