-- 具名表组升级使用的两个独立DDL阶段。两条语句之间由受控程序事务转换并核验，不能连续直接执行。
-- 保留原STORED生成值、原身份宽度和完整唯一索引，便于核对正式采用的原银行账号。
ALTER TABLE `${tenant_code}_fund_account`
    MODIFY COLUMN bank_account_no VARBINARY(512) NULL COMMENT '银行账号认证密文，现金账户为空',
    MODIFY COLUMN bank_account_identity VARBINARY(256) NULL COMMENT '银行账号升级中间身份，现金账户为空';

-- 全量解密并核验原记录证据、确认查重值均正好32字节后收窄；不重建账户，不重命名索引。
ALTER TABLE `${tenant_code}_fund_account`
    MODIFY COLUMN bank_account_identity BINARY(32) NULL COMMENT '银行账号同企查重值，现金账户为空';
