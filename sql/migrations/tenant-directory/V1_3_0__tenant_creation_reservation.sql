-- 公共企业创建预留事实：已认证系统管理员在企业表组建表前登记，不代表正式企业已创建。
-- 只允许专用建表器据此创建和核验空表；业务目录、身份与数据仍须在后续单一事务提交。
-- MySQL DDL 不随该事务回滚；失败时保留受保护的预留与空表供精确核验重试，不自动删除。
-- 权限与留存：仅 tenant:create 管理流程及内部建表/审计读取或按状态 CAS；能力摘要不外发。
-- PREPARING 失败或到期、COMPLETED 成功记录均保留；修复或清理须先核精确对象并获单独授权。

CREATE TABLE tenant_creation_reservation (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '平台内创建预留标识',
    tenant_code VARCHAR(32) NOT NULL COMMENT '拟创建的唯一企业编码，按大小写不敏感比较',
    created_by_user_id BIGINT NOT NULL COMMENT '授权发起创建的系统管理员用户 ID',
    operation_id CHAR(36) NOT NULL COMMENT '本次创建操作的随机内部标识',
    capability_sha256 CHAR(64) NOT NULL COMMENT '内部创建能力的 SHA256，不保存原能力值',
    template_catalog_sha256 CHAR(64) NOT NULL COMMENT '获准创建的企业表组模板目录 SHA256',
    state VARCHAR(16) NOT NULL COMMENT 'PREPARING 或 COMPLETED，由应用校验',
    expires_at DATETIME(6) NOT NULL COMMENT '预留事实有效期，超时不得自动建表或重试',
    create_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '预留登记时间，数据库本地时区',
    update_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) COMMENT '预留状态最近更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_tenant_code (tenant_code),
    UNIQUE KEY uk_operation_id (operation_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='平台企业创建预留身份事实';
