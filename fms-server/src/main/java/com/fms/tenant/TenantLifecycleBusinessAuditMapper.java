package com.fms.tenant;

import com.fms.audit.TenantAuditEventRow;
import com.fms.audit.TenantAuditSourceComparison;
import java.math.BigInteger;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 已核企业生命周期主事务中目标企业的固定审计SQL。 */
@Mapper
interface TenantLifecycleBusinessAuditMapper {
    String SOURCE_COMPARISON_SCOPE = "<script><bind name=\"checked\" value=\"@com.fms.tenant.PlatformTenantBusinessAuditWriter$Scope@requireForEnterpriseComparison(scope)\"/>";

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.PlatformTenantBusinessAuditWriter$Scope@requireForAllocation(scope)\"/> SELECT UUID_SHORT()</script>")
    BigInteger allocate(@Param("scope") PlatformTenantBusinessAuditWriter.Scope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.PlatformTenantBusinessAuditWriter$Scope@requireForIdentityLock(scope)\"/>"
        + " SELECT guard_id FROM `${checked.enterpriseAuditGuardTable}` ORDER BY guard_id FOR UPDATE</script>")
    List<Integer> lockIdentity(@Param("scope") PlatformTenantBusinessAuditWriter.Scope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(SOURCE_COMPARISON_SCOPE + "<bind name=\"eventTable\" value=\"checked.comparisonEventTable\"/>"
        + TenantAuditSourceComparison.ONLINE_SQL + "</script>")
    List<TenantAuditEventRow.StoredEvent> candidates(@Param("scope") PlatformTenantBusinessAuditWriter.Scope scope,
        @Param("afterEventId") Long afterEventId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(SOURCE_COMPARISON_SCOPE + TenantAuditSourceComparison.ARCHIVE_SQL + "</script>")
    List<TenantAuditSourceComparison.ArchiveCandidate> archivedCandidates(
        @Param("scope") PlatformTenantBusinessAuditWriter.Scope scope,
        @Param("cursor") TenantAuditSourceComparison.ArchiveCandidate cursor);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.PlatformTenantBusinessAuditWriter$Scope@requireForEnterpriseInsert(scope,row)"/>
        <bind name="source" value="checked.sourceColumns"/>
        INSERT INTO `${checked.enterpriseAuditEventTable}`
          (event_id,event_schema_version,tenant_code,tenant_name,actor_kind,operator_user_id,operator_username,
           operator_real_name,client_ip,module_code,action_type,target_type,target_code,change_summary,
           before_snapshot,after_snapshot,cross_tenant,source_tenant_code,occurred_at_iso,
           source_namespace,source_event_key,source_subevent_present,source_identity_hash)
        VALUES (#{row.eventId,jdbcType=BIGINT},1,#{row.tenantCode,jdbcType=VARCHAR},#{row.tenantName,jdbcType=VARCHAR},
          'PLATFORM_USER',#{row.operatorUserId,jdbcType=BIGINT},#{row.operatorUsername,jdbcType=VARCHAR},
          #{row.operatorRealName,jdbcType=LONGVARCHAR},#{row.clientIp,jdbcType=VARCHAR},'01',
          #{row.actionType,jdbcType=VARCHAR},#{row.targetType,jdbcType=VARCHAR},#{row.targetCode,jdbcType=VARCHAR},
          #{row.changeSummary,jdbcType=VARCHAR},
          #{row.beforeSnapshot,jdbcType=LONGVARCHAR},#{row.afterSnapshot,jdbcType=LONGVARCHAR},0,NULL,#{row.occurredAtIso,jdbcType=CHAR},
          #{source.namespace,jdbcType=VARBINARY},#{source.eventKey,jdbcType=LONGVARBINARY},
          #{source.subeventPresent,jdbcType=TINYINT},#{source.identityHash,jdbcType=BINARY})
        </script>
        """)
    int append(@Param("scope") PlatformTenantBusinessAuditWriter.Scope scope, @Param("row") TenantAuditEventRow row);
}
