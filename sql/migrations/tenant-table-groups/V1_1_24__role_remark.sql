-- 企业角色增加可选备注，既有角色保留NULL，不回填业务资料。
-- DDL隐式提交。停写并核对备份、原表及版本；中断后依原计划核对结构、原行和版本再续行。
ALTER TABLE `${tenant_code}_role`
    ADD COLUMN remark LONGTEXT NULL COMMENT '角色备注，历史未设置保留NULL';
