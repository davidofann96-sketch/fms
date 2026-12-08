-- 企业表组版本登记。数据迁移与目标业务行在同一事务完成后写入版本记录。
-- 本表仅保存当前企业组的模板文件名与内容摘要；不保存数据库凭据或所有者企业列。
-- 失败时核对已有结构和版本记录，禁止覆盖不同摘要或假定 DDL 已回滚。

CREATE TABLE IF NOT EXISTS `${tenant_code}_schema_version` (
    template_code VARCHAR(64) NOT NULL COMMENT '已完成的版本模板文件名，不含路径',
    template_sha256 CHAR(64) NOT NULL COMMENT '版本模板 UTF-8 原文的 SHA256',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '本企业表组该模板完成时间',
    PRIMARY KEY (template_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='企业表组模板版本登记';
