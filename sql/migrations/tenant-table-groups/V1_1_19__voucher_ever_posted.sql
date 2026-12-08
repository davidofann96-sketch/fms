-- 07企业凭证记录曾正式记账的持久事实，只增加一列。
-- 存量凭证保留 NULL，无权威历史证据不得根据当前状态补值。
-- DDL 隐式提交，续行前核对原表与目标列定义；恢复须保全已形成的记账事实。

ALTER TABLE `${tenant_code}_voucher`
    ADD COLUMN ever_posted TINYINT UNSIGNED NULL COMMENT '曾正式记账为1，新建未记账为0，历史未核实为NULL';
