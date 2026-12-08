-- 会计期间企业表组初始结构；仅在完整目录、备份、版本门禁和可信企业身份就绪后执行。
-- 本组目标表是期间、规则与年度启用锚点的唯一权威；不导入旧 JSON 业务数据。
-- 失败时保留已建的空表，核对结构及数据后重试或从已验证备份恢复，不假定 DDL 可回滚。
-- 原字符串标识使用严格 UTF8 字节；自由名称保全原文。规则名称唯一由应用完整名称查重和数据库排他事务落实，不能只比较前缀或哈希。

CREATE TABLE IF NOT EXISTS `${tenant_code}_accounting_period` (
    id VARBINARY(256) NOT NULL COMMENT '稳定月度期间 ID 的严格 UTF8 字节，供凭证、报表和期初余额引用',
    year INT NOT NULL COMMENT '会计年度',
    month INT NOT NULL COMMENT '原月份整数，新业务校验范围 1 至 12',
    period_name LONGTEXT NULL COMMENT '期间名称，NULL 与空串分别保留',
    start_date DATE NULL COMMENT '期间开始业务日期',
    end_date DATE NULL COMMENT '期间结束业务日期',
    status VARCHAR(64) NULL COMMENT '期间状态文字，按现有正式状态语义校验',
    carried_rule_count INT NOT NULL COMMENT '本次已结转的适用规则数量',
    enabled_rule_count INT NOT NULL COMMENT '本次适用且启用的规则数量',
    draft_voucher_count INT NOT NULL COMMENT '本次结转生成的草稿凭证数量',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录最近更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_year_month (year, month)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业月度会计期间';

CREATE TABLE IF NOT EXISTS `${tenant_code}_accounting_period_rule` (
    rule_code VARBINARY(256) NOT NULL COMMENT '企业内稳定结转规则编码的严格 UTF8 字节',
    rule_name LONGTEXT NULL COMMENT '完整规则名称，业务同名检查须覆盖完整值',
    source_scope LONGTEXT NULL COMMENT '来源科目范围，NULL 与空串分别保留',
    target_subject_code VARBINARY(256) NULL COMMENT '目标科目编码的严格 UTF8 字节',
    direction VARCHAR(64) NULL COMMENT '借贷结转方向代码',
    frequency VARCHAR(64) NULL COMMENT '每月、仅十二月或每年频次代码',
    carry_forward_voucher_mode VARCHAR(16) NULL COMMENT '结转凭证生成方式；NULL仅表示未明确的未知值，不推定合并或分开',
    enabled TINYINT(1) NOT NULL COMMENT '规则是否启用，1 为启用',
    system_preset TINYINT(1) NOT NULL COMMENT '是否从系统模板复制，1 为是',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录最近更新时间',
    PRIMARY KEY (rule_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业期末结转规则';

CREATE TABLE IF NOT EXISTS `${tenant_code}_accounting_period_enabled` (
    year INT NOT NULL COMMENT '会计年度',
    period_id VARBINARY(256) NOT NULL COMMENT '本年度稳定月度期间 ID 的严格 UTF8 字节，须同企业同年度',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录最近更新时间',
    PRIMARY KEY (year),
    UNIQUE KEY uk_period_id (period_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业每年度启用期间';
