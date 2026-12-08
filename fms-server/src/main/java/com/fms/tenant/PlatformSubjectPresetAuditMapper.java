package com.fms.tenant;

import java.math.BigInteger;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 平台科目预置复制、发布及取消发布的固定审计写入。 */
@Mapper
interface PlatformSubjectPresetAuditMapper {
    String SOURCE_COMPARISON_SCOPE = """
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$SystemSubjectPresetScope@requireForAuditComparison(scope,row)"/>
        """;

    record Row(long eventId, long operatorUserId, byte[] operatorUsername, String operatorRealName, String clientIp,
        String actionType, byte[] targetCode, String beforeState, String afterState, String occurredAtIso,
        byte[] sourceNamespace, byte[] sourceEventKey, Integer sourceSubeventPresent, byte[] sourceIdentityHash) {
        PlatformAuditIdentityComparison.Event proposedEvent() {
            return new PlatformAuditIdentityComparison.Event(eventId, 1, "PLATFORM_USER", operatorUserId,
                operatorUsername, operatorRealName, clientIp, "04", actionType, "科目预置版本", targetCode,
                "SUCCESS", actionType, PlatformAuditIdentityComparison.currentJsonObject(beforeState),
                PlatformAuditIdentityComparison.currentJsonObject(afterState), null, occurredAtIso, null,
                new PlatformAuditIdentityComparison.Identity(sourceNamespace, sourceEventKey, sourceSubeventPresent,
                    null, sourceIdentityHash));
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.TenantTableRouteService$SystemSubjectPresetScope@requireForAuditAllocation(scope)\"/> SELECT UUID_SHORT()</script>")
    BigInteger allocateId(@Param("scope") TenantTableRouteService.SystemSubjectPresetScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.TenantTableRouteService$SystemSubjectPresetScope@requireForAuditIdentityLock(scope)\"/>"
        + " SELECT guard_id FROM platform_audit_identity_guard ORDER BY guard_id FOR UPDATE</script>")
    List<Integer> lockIdentity(@Param("scope") TenantTableRouteService.SystemSubjectPresetScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(SOURCE_COMPARISON_SCOPE + PlatformTenantBusinessAuditMapper.PARENT_EVENT_CANDIDATES_SQL + "</script>")
    List<PlatformTenantBusinessAuditMapper.StoredRow> candidates(
        @Param("scope") TenantTableRouteService.SystemSubjectPresetScope scope,
        @Param("row") Row row, @Param("afterEventId") Long afterEventId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$SystemSubjectPresetScope@requireForAuditInsert(scope,row)"/>
        INSERT INTO platform_business_audit_event
          (event_id,event_schema_version,actor_kind,operator_user_id,operator_username,operator_real_name,client_ip,
           module_code,action_type,target_type,target_code,result_code,change_summary,before_state,after_state,occurred_at_iso,
           source_namespace,source_event_key,source_subevent_present,source_identity_hash)
        VALUES (#{row.eventId,jdbcType=BIGINT},1,'PLATFORM_USER',#{row.operatorUserId,jdbcType=BIGINT},
          #{row.operatorUsername,jdbcType=VARBINARY},#{row.operatorRealName,jdbcType=LONGVARCHAR},#{row.clientIp,jdbcType=VARCHAR},
          '04',#{row.actionType,jdbcType=VARCHAR},'科目预置版本',#{row.targetCode,jdbcType=VARBINARY},'SUCCESS',
          #{row.actionType,jdbcType=VARCHAR},CAST(#{row.beforeState,jdbcType=LONGVARCHAR} AS JSON),
          CAST(#{row.afterState,jdbcType=LONGVARCHAR} AS JSON),#{row.occurredAtIso,jdbcType=CHAR},
          #{row.sourceNamespace,jdbcType=VARBINARY},#{row.sourceEventKey,jdbcType=LONGVARBINARY},
          #{row.sourceSubeventPresent,jdbcType=TINYINT},#{row.sourceIdentityHash,jdbcType=BINARY})
        </script>
        """)
    int append(@Param("scope") TenantTableRouteService.SystemSubjectPresetScope scope, @Param("row") Row row);
}
