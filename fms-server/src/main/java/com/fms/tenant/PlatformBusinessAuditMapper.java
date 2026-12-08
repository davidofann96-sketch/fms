package com.fms.tenant;

import java.math.BigInteger;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 平台公共报表模板四项固定动作的业务审计。 */
@Mapper
interface PlatformBusinessAuditMapper {
    String SOURCE_COMPARISON_SCOPE = """
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$SystemReportTemplateWriteScope@requireForAuditComparison(scope,row)"/>
        """;

    record ReportTemplateAuditRow(long eventId, Long operatorUserId, byte[] operatorUsername,
        String operatorRealName, String clientIp, String actionType, byte[] targetCode,
        String changeSummary, String beforeState, String afterState, String occurredAtIso,
        byte[] sourceNamespace, byte[] sourceEventKey, Integer sourceSubeventPresent, byte[] sourceIdentityHash) {
        PlatformAuditIdentityComparison.Event proposedEvent() {
            return new PlatformAuditIdentityComparison.Event(eventId, 1, "PLATFORM_USER", operatorUserId,
                operatorUsername, operatorRealName, clientIp, "10", actionType, "报表模板", targetCode,
                "SUCCESS", changeSummary, PlatformAuditIdentityComparison.currentJsonObject(beforeState),
                PlatformAuditIdentityComparison.currentJsonObject(afterState), null, occurredAtIso, null,
                new PlatformAuditIdentityComparison.Identity(sourceNamespace, sourceEventKey, sourceSubeventPresent,
                    null, sourceIdentityHash));
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.TenantTableRouteService$SystemReportTemplateWriteScope@requireForAuditAllocation(scope)\"/> SELECT UUID_SHORT()</script>")
    BigInteger allocateId(@Param("scope") TenantTableRouteService.SystemReportTemplateWriteScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.TenantTableRouteService$SystemReportTemplateWriteScope@requireForAuditIdentityLock(scope)\"/>"
        + " SELECT guard_id FROM `${checked.auditIdentityGuardTable}` ORDER BY guard_id FOR UPDATE</script>")
    List<Integer> lockIdentity(@Param("scope") TenantTableRouteService.SystemReportTemplateWriteScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(SOURCE_COMPARISON_SCOPE + PlatformTenantBusinessAuditMapper.PARENT_EVENT_CANDIDATES_SQL + "</script>")
    List<PlatformTenantBusinessAuditMapper.StoredRow> candidates(
        @Param("scope") TenantTableRouteService.SystemReportTemplateWriteScope scope,
        @Param("row") ReportTemplateAuditRow row, @Param("afterEventId") Long afterEventId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$SystemReportTemplateWriteScope@requireForAuditInsert(scope,row)"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('platform_business_audit_event'))"/>
        INSERT INTO `${table}`
          (event_id,event_schema_version,actor_kind,operator_user_id,operator_username,operator_real_name,client_ip,
           module_code,action_type,target_type,target_code,result_code,change_summary,before_state,after_state,occurred_at_iso,
           source_namespace,source_event_key,source_subevent_present,source_subevent_key,source_identity_hash)
        VALUES (#{row.eventId,jdbcType=BIGINT},1,'PLATFORM_USER',#{row.operatorUserId,jdbcType=BIGINT},
          #{row.operatorUsername,jdbcType=VARBINARY},#{row.operatorRealName,jdbcType=LONGVARCHAR},#{row.clientIp,jdbcType=VARCHAR},
          '10',#{row.actionType,jdbcType=VARCHAR},'报表模板',#{row.targetCode,jdbcType=VARBINARY},'SUCCESS',
          #{row.changeSummary,jdbcType=VARCHAR},CAST(#{row.beforeState,jdbcType=LONGVARCHAR} AS JSON),
          CAST(#{row.afterState,jdbcType=LONGVARCHAR} AS JSON),#{row.occurredAtIso,jdbcType=CHAR},
          #{row.sourceNamespace,jdbcType=VARBINARY},#{row.sourceEventKey,jdbcType=BLOB},
          #{row.sourceSubeventPresent,jdbcType=TINYINT},NULL,#{row.sourceIdentityHash,jdbcType=BINARY})
        </script>
        """)
    int append(@Param("scope") TenantTableRouteService.SystemReportTemplateWriteScope scope,
        @Param("row") ReportTemplateAuditRow row);
}
