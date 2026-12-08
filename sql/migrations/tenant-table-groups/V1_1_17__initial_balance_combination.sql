-- 06手工期初完整辅助组合。仅新增企业组合及组合值两表，复用原期初主档所属年度、期间和科目键。
-- 一个组只保存一次金额；空组合以有金额的组合行、零条组合值表示。旧辅助明细原样保留，不自动补造组合。
-- 先建组合再建组合值。DDL中断时保留现场，比较目录精确结构后只续建缺失目标。
-- 恢复须保全两表与原主档的一致性，不自动删除组合或回到会忽略组合的版本。

CREATE TABLE IF NOT EXISTS `${tenant_code}_initial_balance_combo` (
    `year` INT NOT NULL COMMENT '所属原期初主档会计年度',
    `period_id` VARBINARY(256) NOT NULL COMMENT '所属本企主档期间ID的原UTF8字节',
    `subject_code` VARCHAR(64) NOT NULL COMMENT '所属原期初主档科目编码，保持精确比较',
    `combination_key` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '按稳定维度和值对规范排序后的完整组合SHA256',
    `combination_ordinal` INT NOT NULL COMMENT '录入组合顺序，从1起，排序不改变组合身份',
    `opening_balance` DECIMAL(18,6) NOT NULL COMMENT '本组合期初金额，仅计一次，方向沿原主档实际方向',
    `amount_text` LONGTEXT NOT NULL COMMENT '本组合提交的十进制金额原文',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '真实物理创建时间，按会话时区记录',
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '真实物理更新时间，按会话时区记录',
    PRIMARY KEY (`year`, `period_id`, `subject_code`, `combination_key`),
    UNIQUE KEY uk_initial_balance_combination_ordinal (`year`, `period_id`, `subject_code`, `combination_ordinal`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业期初余额完整辅助组合及金额';

CREATE TABLE IF NOT EXISTS `${tenant_code}_initial_balance_combo_value` (
    `year` INT NOT NULL COMMENT '所属本企组合会计年度',
    `period_id` VARBINARY(256) NOT NULL COMMENT '所属本企组合期间ID的原UTF8字节',
    `subject_code` VARCHAR(64) NOT NULL COMMENT '所属本企组合科目编码，保持精确比较',
    `combination_key` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '所属完整组合的稳定摘要',
    `dimension_ordinal` INT NOT NULL COMMENT '原组合内的维度录入次序，从1起',
    `dim_type_id` VARCHAR(64) COLLATE utf8mb4_bin NOT NULL COMMENT '05已核本企维度类型稳定文本身份',
    `value_id` BIGINT NOT NULL COMMENT '05已核本企同维度的稳定辅助值ID',
    `dim_name` LONGTEXT NOT NULL COMMENT '写入时维度名称快照',
    `value_code` VARCHAR(64) NOT NULL COMMENT '写入时辅助值编码快照',
    `value_name` LONGTEXT NOT NULL COMMENT '写入时辅助值显示名称快照',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '真实物理创建时间，按会话时区记录',
    PRIMARY KEY (`year`, `period_id`, `subject_code`, `combination_key`, `dim_type_id`),
    UNIQUE KEY uk_initial_balance_dimension_ordinal (`year`, `period_id`, `subject_code`, `combination_key`, `dimension_ordinal`),
    KEY idx_initial_balance_combination_value (`dim_type_id`, `value_id`, `year`, `period_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业期初辅助组合的稳定维度和值及历史显示快照';
