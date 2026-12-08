package com.fms.audit;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component("auditSchemaInitializer")
@Profile("!audit-in-memory")
@DependsOn("jdbcTemplate")
class AuditSchemaInitializer {
    AuditSchemaInitializer(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, true);
    }

    @Autowired
    AuditSchemaInitializer(JdbcTemplate jdbcTemplate, @Value("${fms.schema.auto-initialize:true}") boolean autoInitialize) {
        if (!autoInitialize) return;
        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS fms_audit_event (
              event_id BIGINT NOT NULL PRIMARY KEY,
              tenant_code VARCHAR(64) NOT NULL,
              action_name VARCHAR(128) NOT NULL,
              target_type VARCHAR(128) NOT NULL,
              target_code VARCHAR(256) NOT NULL,
              before_snapshot TEXT NOT NULL,
              after_snapshot TEXT NOT NULL,
              operator_name VARCHAR(1024) NOT NULL,
              cross_tenant BOOLEAN NOT NULL DEFAULT FALSE,
              source_tenant_code VARCHAR(64) NULL,
              created_at DATETIME NOT NULL,
              INDEX idx_fms_audit_event_tenant (tenant_code, created_at)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
        """);
        jdbcTemplate.execute("ALTER TABLE fms_audit_event MODIFY operator_name VARCHAR(1024) NOT NULL");
        addColumnIfMissing(jdbcTemplate, "fms_audit_event", "cross_tenant", "BOOLEAN NOT NULL DEFAULT FALSE");
        addColumnIfMissing(jdbcTemplate, "fms_audit_event", "source_tenant_code", "VARCHAR(64) NULL");
        jdbcTemplate.execute("DROP TRIGGER IF EXISTS trg_fms_audit_event_no_update");
        jdbcTemplate.execute("DROP TRIGGER IF EXISTS trg_fms_audit_event_no_delete");
        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS fms_audit_event_archive LIKE fms_audit_event
        """);
        addColumnIfMissing(jdbcTemplate, "fms_audit_event_archive", "cross_tenant", "BOOLEAN NOT NULL DEFAULT FALSE");
        addColumnIfMissing(jdbcTemplate, "fms_audit_event_archive", "source_tenant_code", "VARCHAR(64) NULL");
    }

    private void addColumnIfMissing(JdbcTemplate jdbcTemplate, String tableName, String columnName, String definition) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM information_schema.columns
            WHERE table_schema = DATABASE() AND table_name = ? AND column_name = ?
            """, Integer.class, tableName, columnName);
        if (count != null && count == 0) {
            jdbcTemplate.execute("ALTER TABLE " + tableName + " ADD COLUMN " + columnName + " " + definition);
        }
    }
}
