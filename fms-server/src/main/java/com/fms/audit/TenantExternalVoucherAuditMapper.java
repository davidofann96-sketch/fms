package com.fms.audit;

import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.ExternalVoucherWriteScope;
import java.util.Objects;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 外部单据凭证写入的固定同事务审计编号与追加。 */
@Mapper
interface TenantExternalVoucherAuditMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedScope\" value=\"@com.fms.audit.TenantExternalVoucherAuditMapper$Guard@requireAllocation(scope)\"/>"
        + " SELECT UUID_SHORT()</script>")
    java.math.BigInteger allocateId(@Param("scope") ExternalVoucherWriteScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedScope\" value=\"@com.fms.audit.TenantExternalVoucherAuditMapper$Guard@requireIdentityLock(scope)\"/>"
        + "<bind name=\"access\" value=\"@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('audit_identity_guard')\"/>"
        + " SELECT guard_id FROM `${checkedScope.getTable(access)}` ORDER BY guard_id FOR UPDATE</script>")
    List<Integer> lockIdentity(@Param("scope") ExternalVoucherWriteScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ExternalVoucherWriteScope@requireForAuditEventComparison(scope)"/>
        <bind name="eventTable" value="checked.comparisonEventTable"/>
        """ + TenantAuditSourceComparison.ONLINE_SQL + "</script>")
    List<TenantAuditEventRow.StoredEvent> findSourceCandidates(@Param("scope") ExternalVoucherWriteScope scope,
        @Param("afterEventId") Long afterEventId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ExternalVoucherWriteScope@requireForAuditArchiveComparison(scope)"/>
        """ + TenantAuditSourceComparison.ARCHIVE_SQL + "</script>")
    List<TenantAuditSourceComparison.ArchiveCandidate> findArchivedSources(@Param("scope") ExternalVoucherWriteScope scope,
        @Param("cursor") TenantAuditSourceComparison.ArchiveCandidate cursor);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedScope" value="@com.fms.audit.TenantExternalVoucherAuditMapper$Guard@requireSuccess(scope,row)"/>
        <bind name="access" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('audit_event')"/>
        <bind name="source" value="checkedScope.sourceColumns"/>
        INSERT INTO `${checkedScope.getTable(access)}`
          (event_id,event_schema_version,tenant_code,tenant_name,actor_kind,operator_user_id,operator_username,
           operator_real_name,client_ip,module_code,action_type,target_type,target_code,change_summary,
           before_snapshot,after_snapshot,cross_tenant,source_tenant_code,occurred_at_iso,
           source_namespace,source_event_key,source_subevent_present,source_identity_hash)
        VALUES
          (#{row.eventId,jdbcType=BIGINT},1,#{row.tenantCode,jdbcType=VARCHAR},#{row.tenantName,jdbcType=VARCHAR},
           #{row.actorKind,jdbcType=VARCHAR},#{row.operatorUserId,jdbcType=BIGINT},#{row.operatorUsername,jdbcType=VARCHAR},
           #{row.operatorRealName,jdbcType=VARCHAR},#{row.clientIp,jdbcType=VARCHAR},#{row.moduleCode,jdbcType=VARCHAR},
           #{row.actionType,jdbcType=VARCHAR},#{row.targetType,jdbcType=VARCHAR},#{row.targetCode,jdbcType=VARCHAR},
           #{row.changeSummary,jdbcType=VARCHAR},#{row.beforeSnapshot,jdbcType=VARCHAR},#{row.afterSnapshot,jdbcType=VARCHAR},
           #{row.crossTenant,jdbcType=TINYINT},#{row.sourceTenantCode,jdbcType=VARCHAR},#{row.occurredAtIso,jdbcType=VARCHAR},
           #{source.namespace,jdbcType=VARBINARY},#{source.eventKey,jdbcType=LONGVARBINARY},
           #{source.subeventPresent,jdbcType=TINYINT},#{source.identityHash,jdbcType=BINARY})
        </script>
        """)
    int appendSuccess(@Param("scope") ExternalVoucherWriteScope scope,
        @Param("row") TenantAuditEventRow row);

    final class Guard {
        private Guard() { }

        public static ExternalVoucherWriteScope requireAllocation(ExternalVoucherWriteScope scope) {
            ExternalVoucherWriteScope checked = ExternalVoucherWriteScope.requireForSql(scope,
                BusinessTableAccess.insert("audit_event"));
            if (checked.getAuditEventTable() == null || checked.getAuditEventTable().isBlank()) {
                throw new IllegalStateException("凭证审计固定表不可用");
            }
            return checked;
        }

        public static ExternalVoucherWriteScope requireSuccess(ExternalVoucherWriteScope scope,
            TenantAuditEventRow row) {
            if (scope == null) throw new IllegalArgumentException("凭证审计追加能力不能为空");
            ExternalVoucherWriteScope.AuditIdentity facts = scope.auditIdentity();
            ExternalVoucherWriteScope checked = ExternalVoucherWriteScope.requireForAuditInsert(scope);
            if (row == null || !Objects.equals(facts.tenantCode(), row.tenantCode())
                || !Objects.equals(facts.tenantName(), row.tenantName())
                || !Objects.equals(facts.actorKind(), row.actorKind())
                || !Objects.equals(facts.operatorUserId(), row.operatorUserId())
                || !Objects.equals(facts.operatorUsername(), row.operatorUsername())
                || !Objects.equals(facts.operatorRealName(), row.operatorRealName())
                || !Objects.equals(facts.clientIp(), row.clientIp())
                || facts.crossTenant() != row.crossTenant()
                || !Objects.equals(facts.sourceTenantCode(), row.sourceTenantCode())
                || !"07".equals(row.moduleCode()) || !"VOUCHER".equals(row.targetType())) {
                throw new IllegalArgumentException("凭证审计行与当前外部单据写入能力不一致");
            }
            return checked;
        }

        public static ExternalVoucherWriteScope requireIdentityLock(ExternalVoucherWriteScope scope) {
            return ExternalVoucherWriteScope.requireForAuditIdentityLock(scope);
        }
    }
}
