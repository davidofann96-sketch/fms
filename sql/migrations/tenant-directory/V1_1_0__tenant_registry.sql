CREATE TABLE IF NOT EXISTS tenant (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    tenant_code VARCHAR(32) NOT NULL,
    tenant_name VARCHAR(128) NOT NULL,
    short_name VARCHAR(128),
    accounting_standard VARCHAR(16) NOT NULL,
    carry_forward_method VARCHAR(32) NOT NULL,
    status VARCHAR(16) NOT NULL COMMENT 'enabled|disabled',
    config_json JSON,
    initialization_json JSON,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_tenant_code (tenant_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
