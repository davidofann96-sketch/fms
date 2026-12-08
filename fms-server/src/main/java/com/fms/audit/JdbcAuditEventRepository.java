package com.fms.audit;

import java.sql.Timestamp;
import java.util.List;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!audit-in-memory")
@DependsOn("auditSchemaInitializer")
class JdbcAuditEventRepository implements AuditEventRepository {
    private final JdbcTemplate jdbcTemplate;

    JdbcAuditEventRepository(AuditJdbcTemplateFactory auditJdbcTemplateFactory) {
        this.jdbcTemplate = auditJdbcTemplateFactory.jdbcTemplate();
    }

    @Override
    public AuditEvent save(AuditEvent event) {
        jdbcTemplate.update("""
            INSERT INTO fms_audit_event
            (event_id, tenant_code, action_name, target_type, target_code, before_snapshot, after_snapshot, operator_name, cross_tenant, source_tenant_code, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """, event.eventId(), event.tenantCode(), event.action(), event.targetType(), event.targetCode(),
            event.beforeSnapshot(), event.afterSnapshot(), event.operator(), event.crossTenant(), event.sourceTenantCode(),
            Timestamp.valueOf(event.createTime()));
        return event;
    }

    @Override
    public synchronized long nextId() {
        Long next = jdbcTemplate.queryForObject("SELECT UUID_SHORT()", Long.class);
        return next == null ? 1L : next;
    }

    @Override
    public List<AuditEvent> findByTenant(String tenantCode) {
        return jdbcTemplate.query("""
            SELECT event_id, tenant_code, action_name, target_type, target_code, before_snapshot, after_snapshot, operator_name, cross_tenant, source_tenant_code, created_at
            FROM fms_audit_event WHERE tenant_code=? ORDER BY created_at DESC, event_id DESC
            """, (rs, rowNum) -> new AuditEvent(
                rs.getLong("event_id"), rs.getString("tenant_code"), rs.getString("action_name"),
                rs.getString("target_type"), rs.getString("target_code"), rs.getString("before_snapshot"),
                rs.getString("after_snapshot"), rs.getString("operator_name"), rs.getBoolean("cross_tenant"),
                rs.getString("source_tenant_code"), rs.getTimestamp("created_at").toLocalDateTime()
            ), tenantCode);
    }

    @Override
    public void clear() {
        throw new UnsupportedOperationException("审计日志不可删除");
    }
}
