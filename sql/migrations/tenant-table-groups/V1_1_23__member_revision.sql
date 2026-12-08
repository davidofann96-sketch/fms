-- 为本企业成员的并发编辑建立修订起点；既有成员和新成员初始为1。
-- DDL隐式提交。停写并核对备份、原表及版本；中断后依原计划核对结构、初值和版本再续行。
ALTER TABLE `${tenant_code}_user`
    ADD COLUMN member_revision BIGINT NOT NULL DEFAULT 1 COMMENT '企业成员资料修订号，自1开始，受控成员写入时递增';
