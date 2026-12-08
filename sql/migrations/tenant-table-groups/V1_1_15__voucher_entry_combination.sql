-- 07凭证分录的完整辅助组合及组合值。仅给目标企业新增两张表，不更新旧凭证、旧辅助项或已记账金额。
-- 先建组合再建组合值；只在应用同事务成功后形成组合事实。历史无组合行时保留来源未知。
-- 升级遇中断保全现场；按目录比对已创建表的精确结构，恢复只续建确认缺失的目标。
-- 如已提交新组合，恢复时保全两表与原凭证的一致性，禁止回退到忽略组合的旧程序或自动删除新事实。

CREATE TABLE IF NOT EXISTS `${tenant_code}_voucher_entry_combination` (
    `combination_id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '本企凭证分录组合稳定ID',
    `entry_id` BIGINT NOT NULL COMMENT '所属同企业凭证原分录ID',
    `combination_key` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '按稳定维度和值对规范排序后的完整组合SHA256，原元组保存在组合值表',
    `combination_ordinal` INT NOT NULL COMMENT '本分录原组合顺序，从1起，仅用于展示和追溯',
    `debit_amount` DECIMAL(18,6) NOT NULL COMMENT '本组合原借方金额，遵循来源合法符号及精度',
    `credit_amount` DECIMAL(18,6) NOT NULL COMMENT '本组合原贷方金额，遵循来源合法符号及精度',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '真实物理创建时间，按会话时区记录',
    PRIMARY KEY (`combination_id`),
    UNIQUE KEY uk_entry_combination_key (`entry_id`, `combination_key`),
    UNIQUE KEY uk_entry_combination_ordinal (`entry_id`, `combination_ordinal`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业凭证原分录的完整辅助组合金额';

CREATE TABLE IF NOT EXISTS `${tenant_code}_voucher_entry_combination_value` (
    `combination_id` BIGINT NOT NULL COMMENT '所属同企业分录辅助组合ID',
    `dim_type_id` VARCHAR(64) COLLATE utf8mb4_bin NOT NULL COMMENT '05已核本企维度类型的稳定文本身份',
    `value_id` BIGINT NOT NULL COMMENT '05已核同企业同维度的稳定辅助值ID',
    `dim_code` VARCHAR(64) NOT NULL COMMENT '分录保存时确认的维度编码快照',
    `dim_name` LONGTEXT NOT NULL COMMENT '分录保存时确认的维度名称快照',
    `value_code` VARCHAR(64) NOT NULL COMMENT '分录保存时确认的辅助值编码快照',
    `value_name` LONGTEXT NOT NULL COMMENT '分录保存时确认的辅助值原显示名称快照',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '真实物理创建时间，按会话时区记录',
    PRIMARY KEY (`combination_id`, `dim_type_id`),
    KEY idx_stable_value_ref (`dim_type_id`, `value_id`, `combination_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业凭证辅助组合的稳定维度和值引用及显示快照';
