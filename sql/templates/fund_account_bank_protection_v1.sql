-- 新装使用银行账号最终保护结构，各业务字段和索引仍沿原资金账户。
CREATE TABLE IF NOT EXISTS `${tenant_code}_fund_account` (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '原资金账户编号',
    account_code VARBINARY(256) NULL COMMENT '原资金账户编码的UTF8字节',
    account_name LONGTEXT NULL COMMENT '原资金账户名称',
    account_type VARBINARY(256) NULL COMMENT '原资金账户类型编码的UTF8字节',
    subject_code VARBINARY(256) NULL COMMENT '原关联科目编码的UTF8字节',
    subject_name LONGTEXT NULL COMMENT '原关联科目名称快照',
    bank_name LONGTEXT NULL COMMENT '原开户银行名称',
    bank_account_no VARBINARY(512) NULL COMMENT '银行账号认证密文，现金账户为空',
    branch_info LONGTEXT NULL COMMENT '原支行信息',
    currency_code VARBINARY(256) NULL COMMENT '原币种编码的UTF8字节',
    enabled TINYINT NOT NULL COMMENT '原启用开关，显式保留false',
    current_balance DECIMAL(18,6) NULL COMMENT '原缓存余额事实，不作为已记账余额权威',
    created_at VARCHAR(40) NULL COMMENT '原业务创建时间，保留无偏移形式及纳秒',
    updated_at VARCHAR(40) NULL COMMENT '原业务更新时间，保留无偏移形式及纳秒',
    bank_account_identity BINARY(32) NULL COMMENT '银行账号同企查重值，现金账户为空',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理行创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理行更新时间',
    revision BIGINT NOT NULL DEFAULT 1 COMMENT '资金账户主档修订，初值1，变更时递增',
    UNIQUE KEY uk_account_code (account_code),
    UNIQUE KEY uk_subject_code (subject_code),
    UNIQUE KEY uk_bank_account_identity (bank_account_identity)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业原资金账户及银行账号唯一边界';
