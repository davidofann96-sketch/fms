package com.fms.audit;

import com.fms.audit.TenantAuditEventRow.StoredEvent;
import com.fms.tenant.TenantService;
import java.math.BigInteger;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 企业创建成功的固定事件键与单次追加；不继承通用Mapper。 */
@Mapper
interface TenantCreationAuditMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("<script><bind name=\"checkedContext\" value=\"@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)\"/>"
        + " INSERT INTO `${checkedContext.auditIdentityGuardTable}` (guard_id) VALUES (1)</script>")
    int initializeIdentityGuard(@Param("context") TenantService.ProvisioningContext context);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedContext\" value=\"@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)\"/>"
        + " SELECT guard_id FROM `${checkedContext.auditIdentityGuardTable}` ORDER BY guard_id</script>")
    List<Integer> readInitializedIdentityGuard(@Param("context") TenantService.ProvisioningContext context);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"scope\" value=\"@com.fms.tenant.TenantService$PlatformTenantAuditAppendScope@requireForAllocation(scope)\"/> SELECT UUID_SHORT()</script>")
    BigInteger allocateId(@Param("scope") TenantService.PlatformTenantAuditAppendScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"scope\" value=\"@com.fms.tenant.TenantService$PlatformTenantAuditAppendScope@requireForIdentityLock(scope)\"/>"
        + " SELECT guard_id FROM `${scope.auditIdentityGuardTable}` ORDER BY guard_id FOR UPDATE</script>")
    List<Integer> lockIdentity(@Param("scope") TenantService.PlatformTenantAuditAppendScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantService$PlatformTenantAuditAppendScope@requireForIdentityComparison(scope)"/>
        SELECT EXISTS(SELECT 1 FROM `${checked.archiveBatchTable}`)
             + EXISTS(SELECT 1 FROM `${checked.archiveObjectTable}`)
             + EXISTS(SELECT 1 FROM `${checked.archiveIndexTable}`)
             + EXISTS(SELECT 1 FROM `${checked.archivePinTable}`)
        </script>
        """)
    Integer existingArchiveState(@Param("scope") TenantService.PlatformTenantAuditAppendScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantService$PlatformTenantAuditAppendScope@requireForIdentityComparison(scope)"/>
        <bind name="eventTable" value="checked.auditEventTable"/>
        """ + TenantAuditSourceComparison.ONLINE_SQL + "</script>")
    List<StoredEvent> candidates(@Param("scope") TenantService.PlatformTenantAuditAppendScope scope,
        @Param("afterEventId") Long afterEventId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("<script><bind name=\"scope\" value=\"@com.fms.tenant.TenantService$PlatformTenantAuditAppendScope@requireForInsert(scope,row)\"/>"
        + " INSERT INTO `${scope.auditEventTable}` (event_id,event_schema_version,tenant_code,tenant_name,actor_kind,operator_user_id,operator_username,operator_real_name,client_ip,module_code,action_type,target_type,target_code,change_summary,before_snapshot,after_snapshot,cross_tenant,source_tenant_code,occurred_at_iso,source_namespace,source_event_key,source_subevent_present,source_subevent_key,source_identity_hash)"
        + " VALUES (#{row.eventId,jdbcType=BIGINT},1,#{row.tenantCode,jdbcType=VARCHAR},#{row.tenantName,jdbcType=VARCHAR},#{row.actorKind,jdbcType=VARCHAR},#{row.operatorUserId,jdbcType=BIGINT},#{row.operatorUsername,jdbcType=VARCHAR},#{row.operatorRealName,jdbcType=LONGVARCHAR},#{row.clientIp,jdbcType=VARCHAR},#{row.moduleCode,jdbcType=VARCHAR},#{row.actionType,jdbcType=VARCHAR},#{row.targetType,jdbcType=VARCHAR},#{row.targetCode,jdbcType=VARCHAR},#{row.changeSummary,jdbcType=VARCHAR},#{row.beforeSnapshot,jdbcType=VARCHAR},#{row.afterSnapshot,jdbcType=VARCHAR},#{row.crossTenant,jdbcType=TINYINT},#{row.sourceTenantCode,jdbcType=VARCHAR},#{row.occurredAtIso,jdbcType=VARCHAR},#{scope.sourceNamespace,jdbcType=VARBINARY},#{scope.sourceEventKey,jdbcType=LONGVARBINARY},#{scope.sourceSubeventPresent,jdbcType=TINYINT},NULL,#{scope.sourceIdentityHash,jdbcType=BINARY})</script>")
    int append(@Param("scope") TenantService.PlatformTenantAuditAppendScope scope,
        @Param("row") TenantAuditEventRow row);
}
