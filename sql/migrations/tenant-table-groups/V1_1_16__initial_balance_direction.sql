-- 06企业期初主档保存确认的余额方向及业务金额原文。只增加两列。
-- 原记录在新列保留NULL。旧单边非零额可按原借贷列解释，无来源的方向不回填。
-- DDL隐式提交。重试前核对同企业原表及两列定义，采用原结构升级与恢复入口。
-- 回退按同版备份保全新增事实及原表，本文件不执行回填、删列或数据覆盖。
ALTER TABLE `${tenant_code}_initial_balance`
    ADD COLUMN balance_direction VARCHAR(8) NULL COMMENT '期初余额实际方向借或贷，旧记录未保存为NULL',
    ADD COLUMN amount_text LONGTEXT NULL COMMENT '期初金额的输入原文，未留存为NULL';
