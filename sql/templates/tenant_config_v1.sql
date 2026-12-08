-- TENANT-IMPL-01 enterprise configuration template, version 1.
-- Only the migration/provisioning flow may render a validated canonical directory code.
-- DDL precedes business transactions; never overwrite an unknown existing physical table.
CREATE TABLE `${tenant_code}_tenant_config` (
    id BIGINT NOT NULL COMMENT '企业配置行 ID，唯一固定为 1',
    accounting_standard VARCHAR(16) NOT NULL COMMENT '会计准则：small 或 enterprise',
    carry_forward_method VARCHAR(32) NOT NULL COMMENT '结转方式，采用模块 01 已确认枚举',
    config_json JSON NOT NULL COMMENT '企业管理与业务参数，不含认证秘密',
    initialization_json JSON NOT NULL COMMENT '企业初始化结果与项目清单',
    schema_version VARCHAR(16) NOT NULL COMMENT '企业配置模板版本，当前为 1',
    create_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '企业配置创建时间',
    update_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) COMMENT '企业配置更新时间',
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='企业独立核算与业务配置';
