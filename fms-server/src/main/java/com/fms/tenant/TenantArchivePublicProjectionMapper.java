package com.fms.tenant;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LongTypeHandler;

/** 只读取目标企业成员边和企业审计可见的认证事件，不读取平台资料或原始未知账号。 */
@Mapper
interface TenantArchivePublicProjectionMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "tenant_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class)
    })
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$TenantArchivePublicProjectionReadScope@requireForSql(scope, 'tenant_membership')"/>
        SELECT tenant_id, user_id FROM identity_tenant_member
        WHERE tenant_id = #{checkedScope.tenantId,jdbcType=BIGINT}
        ORDER BY user_id FOR UPDATE
        </script>
        """)
    List<QualificationMemberRow> lockQualificationMembers(
        @Param("scope") TenantTableRouteService.TenantArchivePublicProjectionReadScope scope);

    record QualificationMemberRow(Long tenantId, Long userId) { }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$TenantArchivePublicProjectionReadScope@requireForSql(scope, 'tenant_membership')"/>
        SELECT tenant_id, user_id, login_username, enabled, deleted
        FROM identity_tenant_member
        WHERE tenant_id = #{checkedScope.tenantId,jdbcType=BIGINT}
        ORDER BY user_id
        </script>
        """)
    List<Map<String, Object>> selectTenantMembershipEdges(
        @Param("scope") TenantTableRouteService.TenantArchivePublicProjectionReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$TenantArchivePublicProjectionReadScope@requireForSql(scope, 'tenant_login_audit')"/>
        SELECT event_id, actor_kind, operator_user_id, operator_username, operator_real_name,
               subject_user_id, subject_username, client_ip, module_code, action_type,
               target_type, target_code, change_summary, before_state, after_state, occurred_at_iso
        FROM platform_identity_audit
        WHERE module_code = 'auth'
          AND action_type IN ('AUTH_LOGIN_SUCCESS', 'AUTH_LOGIN_FAILURE')
          AND target_type IN ('TENANT_USER', 'UNKNOWN_TENANT_ACCOUNT')
          AND target_code = #{checkedScope.tenantCodeBytes,jdbcType=VARBINARY}
        ORDER BY event_id
        </script>
        """)
    List<Map<String, Object>> selectTenantLoginAuditEvents(
        @Param("scope") TenantTableRouteService.TenantArchivePublicProjectionReadScope scope);
}
