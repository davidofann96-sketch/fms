package com.fms.auth;

import com.fms.audit.TenantAuditEventRow;
import com.fms.tenant.TenantTableRouteService.IdentityAuditAppendScope;
import java.math.BigInteger;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 本人改密固定审计编号、企业锚与追加。 */
@Mapper
interface PasswordChangeAuditMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name='checked' value='@com.fms.tenant.TenantTableRouteService$IdentityAuditAppendScope@requireForAllocation(scope)'/> SELECT UUID_SHORT()</script>")
    BigInteger allocate(@Param("scope") IdentityAuditAppendScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name='checked' value='@com.fms.tenant.TenantTableRouteService$IdentityAuditAppendScope@requireForGuard(scope)'/>"
        + " SELECT guard_id FROM `${checked.guardTable}` ORDER BY guard_id FOR UPDATE</script>")
    List<Integer> lockGuard(@Param("scope") IdentityAuditAppendScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$IdentityAuditAppendScope@requireForInsert(scope,row)"/>
        INSERT INTO `${checked.eventTable}`
          (event_id,event_schema_version,tenant_code,tenant_name,actor_kind,operator_user_id,operator_username,
           operator_real_name,client_ip,module_code,action_type,target_type,target_code,change_summary,
           before_snapshot,after_snapshot,cross_tenant,source_tenant_code,occurred_at_iso)
        VALUES
          (#{row.eventId,jdbcType=BIGINT},1,#{row.tenantCode,jdbcType=VARCHAR},#{row.tenantName,jdbcType=VARCHAR},
           #{row.actorKind,jdbcType=VARCHAR},#{row.operatorUserId,jdbcType=BIGINT},#{row.operatorUsername,jdbcType=VARCHAR},
           #{row.operatorRealName,jdbcType=LONGVARCHAR},#{row.clientIp,jdbcType=VARCHAR},#{row.moduleCode,jdbcType=VARCHAR},
           #{row.actionType,jdbcType=VARCHAR},#{row.targetType,jdbcType=VARCHAR},#{row.targetCode,jdbcType=VARCHAR},
           #{row.changeSummary,jdbcType=VARCHAR},#{row.beforeSnapshot,jdbcType=LONGVARCHAR},
           #{row.afterSnapshot,jdbcType=LONGVARCHAR},#{row.crossTenant,jdbcType=TINYINT},
           #{row.sourceTenantCode,jdbcType=VARCHAR},#{row.occurredAtIso,jdbcType=CHAR})
        </script>
        """)
    int append(@Param("scope") IdentityAuditAppendScope scope, @Param("row") TenantAuditEventRow row);
}
