-- TENANT-IMPL-01: correct the empty V1.1.0 directory before copying enterprise facts.
-- Fixed migration runner must verify tenant is empty and all legacy identities agree.
-- Existing business values in tenant make this migration ineligible; never discard them.
-- Legacy JSON and all business tables are retained. Recovery requires the verified backup.
ALTER TABLE tenant
    MODIFY id BIGINT NOT NULL COMMENT '平台企业身份，沿用不可复用身份登记 ID',
    MODIFY tenant_code VARCHAR(32) NOT NULL COMMENT '企业编码，大小写不敏感唯一',
    MODIFY tenant_name VARCHAR(128) NOT NULL COMMENT '企业名称',
    MODIFY short_name VARCHAR(128) NULL COMMENT '企业简称',
    MODIFY status VARCHAR(16) NOT NULL COMMENT '企业状态：enabled 或 disabled',
    MODIFY create_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '企业目录创建时间',
    MODIFY update_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) COMMENT '企业目录更新时间',
    DROP COLUMN accounting_standard,
    DROP COLUMN carry_forward_method,
    DROP COLUMN config_json,
    DROP COLUMN initialization_json;
