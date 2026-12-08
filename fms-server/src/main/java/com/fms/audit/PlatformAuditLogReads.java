package com.fms.audit;

import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantDirectoryMapper;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 平台固定两种审计表的公开列及读取留痕；企业审计仍走稳定目录。 */
@Component
final class PlatformAuditLogReads {
    private final JdbcTemplate jdbc;
    PlatformAuditLogReads(org.springframework.transaction.PlatformTransactionManager manager) {
        if (!(manager instanceof org.springframework.jdbc.datasource.DataSourceTransactionManager primary)
            || primary.getDataSource() == null) throw new IllegalArgumentException("平台读取需要主库事务管理器");
        jdbc = new JdbcTemplate(primary.getDataSource());
    }

    private void requireConnection(AuditService.PlatformReadProof proof) {
        proof.requireCurrent();
        var source = java.util.Objects.requireNonNull(jdbc.getDataSource());
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.hasResource(source))
            throw new IllegalStateException("平台审计读取缺少原主连接");
        var connection = org.springframework.jdbc.datasource.DataSourceUtils.getConnection(source);
        try { proof.requireConnection(connection); }
        finally { org.springframework.jdbc.datasource.DataSourceUtils.releaseConnection(connection,source); }
    }

    record Owner(long id,String code,boolean retired) { }

    List<Owner> owners(AuditService.PlatformReadProof proof,TenantDirectoryMapper directories,String requested,boolean lockRegistry) {
        requireConnection(proof);
        // 原删除入口保留代码登记和审计表组。重复物理前缀不能靠裸事件号分属两个owner。
        var registry = jdbc.query("SELECT tenant_id,tenant_code,retired_at FROM fms_tenant_identity_registry"
            + " WHERE (? IS NULL OR tenant_code=?) ORDER BY tenant_code,tenant_id" + (lockRegistry ? " FOR SHARE" : ""),
            (rs,index)->new Owner(rs.getLong("tenant_id"),rs.getString("tenant_code"),rs.getTimestamp("retired_at") != null),
            requested,requested);
        var byCode = new java.util.HashMap<String,Owner>();
        for (var owner : registry) {
            com.fms.tenant.TenantCodeValidator.requireValid(owner.code());
            if (owner.id() <= 0 || "system".equalsIgnoreCase(owner.code())
                || byCode.putIfAbsent(owner.code().toLowerCase(java.util.Locale.ROOT),owner) != null) throw incomplete();
        }
        var active = directories.findAllDirectories().stream()
            .filter(row -> requested == null || requested.equalsIgnoreCase(row.getTenantCode())).toList();
        for (var row : active) {
            var owner = byCode.get(row.getTenantCode().toLowerCase(java.util.Locale.ROOT));
            if (owner == null || owner.retired() || !row.getTenantCode().equals(owner.code()) || row.getId() != owner.id())
                throw incomplete();
        }
        if (active.size() != registry.stream().filter(o -> !o.retired()).count()) throw incomplete();
        return registry.stream().filter(o -> requested == null || requested.equals(o.code())).toList();
    }

    void requireRetired(AuditService.PlatformReadProof proof,Owner owner) {
        requireConnection(proof);
        Integer existing = jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM fms_tenant_lifecycle_fence"
            + " WHERE tenant_code=? OR tenant_id=?)",Integer.class,owner.code(),owner.id());
        if (!owner.retired() || !Integer.valueOf(0).equals(existing)) throw incomplete();
    }

    private static BusinessException incomplete() {
        return new BusinessException(90150005,"企业审计保全身份无法完整核实",HttpStatus.SERVICE_UNAVAILABLE);
    }

    List<AuditEvent> online(AuditService.PlatformReadProof proof,boolean identity,TenantAuditEventQueryMapper.Criteria criteria) {
        requireConnection(proof);
        String table = identity ? "platform_identity_audit" : "platform_business_audit_event";
        String version = identity ? "NULL" : "event_schema_version";
        return jdbc.query("SELECT event_id,"+version+" AS schema_version,actor_kind,operator_user_id,operator_username,operator_real_name,"
            + "client_ip,module_code,action_type,target_type,target_code,change_summary,CAST(before_state AS CHAR) before_value,"
            + "CAST(after_state AS CHAR) after_value,occurred_at_iso FROM " + table
            + " WHERE occurred_at_iso>=? AND occurred_at_iso<=? AND (? IS NULL OR event_id=?)"
            + " AND (? IS NULL OR operator_user_id=?) AND (OCTET_LENGTH(?)=0 OR BINARY client_ip=BINARY ?)"
            + " AND (? IS NULL OR occurred_at_iso < ? OR (occurred_at_iso=? AND event_id<?)) ORDER BY occurred_at_iso DESC,event_id DESC"
            + (criteria.paged() ? " LIMIT 200" : ""),
            (rs,index)->proof.project(rs.getLong("event_id"),identity,rs.getObject("schema_version",Integer.class),
                rs.getString("actor_kind"),rs.getObject("operator_user_id",Long.class),rs.getString("operator_username"),
                rs.getString("operator_real_name"),rs.getString("client_ip"),rs.getString("module_code"),rs.getString("action_type"),
                rs.getString("target_type"),rs.getString("target_code"),rs.getString("change_summary"),rs.getString("before_value"),
                rs.getString("after_value"),rs.getString("occurred_at_iso"),null),
            criteria.fromIso(),criteria.toIso(),criteria.eventId(),criteria.eventId(),criteria.userId(),criteria.userId(),
            criteria.ip(),criteria.ip(),criteria.cursorTime(),criteria.cursorTime(),criteria.cursorTime(),criteria.cursorId());
    }

    void append(AuditService.PlatformReadProof proof,boolean detail) {
        requireConnection(proof);
        var actor = proof.actor();
        if (!List.of(1).equals(jdbc.queryForList("SELECT guard_id FROM platform_audit_identity_guard ORDER BY guard_id FOR UPDATE",Integer.class)))
            throw new IllegalStateException("平台审计锁锚不可核");
        int count = jdbc.update("INSERT INTO platform_business_audit_event (event_id,event_schema_version,actor_kind,"
            + "operator_user_id,operator_username,operator_real_name,client_ip,module_code,action_type,target_type,target_code,"
            + "result_code,change_summary,before_state,after_state,occurred_at_iso) VALUES (UUID_SHORT(),1,'PLATFORM_USER',"
            + "?,?,?,?,'audit_log',?,'audit_log',?,'SUCCESS',?,JSON_OBJECT(),JSON_OBJECT('scope','PLATFORM',"
            + "'rangeType',?,'result','success'),?)",actor.userId(),actor.username().getBytes(StandardCharsets.UTF_8),
            actor.realName(),actor.clientIp(),detail ? "DETAIL" : "QUERY",detail ? "event_detail" : "event_list",
            detail ? "平台查看审计详情" : "平台查询审计列表",detail ? "DETAIL" : "LIST",
            Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
        if (count != 1) throw new IllegalStateException("平台读取审计未追加");
    }
}
