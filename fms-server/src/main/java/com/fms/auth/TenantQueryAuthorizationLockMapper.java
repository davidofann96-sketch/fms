package com.fms.auth;

import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.type.ByteArrayTypeHandler;

/** 本企查询固定锁序的只读行锁；不解析权限或签发业务范围。 */
@Mapper
interface TenantQueryAuthorizationLockMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "tenant_id", javaType = Long.class), @Arg(column = "user_id", javaType = Long.class),
        @Arg(column = "username", javaType = byte[].class, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class), @Arg(column = "deleted", javaType = Integer.class)
    })
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.auth.CurrentPlatformTenantQueryAuthorizer$CurrentHomeScope@require(scope)"/>
        /*tenant_summary_member_lock*/
        SELECT tenant_id,user_id,login_username AS username,enabled,deleted FROM identity_tenant_member
        WHERE tenant_id=#{checked.tenantId,jdbcType=BIGINT} AND user_id=#{checked.userId,jdbcType=BIGINT} FOR SHARE
        </script>
        """)
    List<CurrentPlatformTenantQueryAuthorizer.UserLockRow> lockMember(
        @Param("scope") CurrentPlatformTenantQueryAuthorizer.CurrentHomeScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "tenant_id", javaType = Long.class), @Arg(column = "user_id", javaType = Long.class),
        @Arg(column = "username", javaType = byte[].class, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class), @Arg(column = "deleted", javaType = Integer.class)
    })
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.auth.CurrentPlatformTenantQueryAuthorizer$CurrentHomeScope@require(scope)"/>
        /*tenant_summary_user_lock*/
        SELECT #{checked.tenantId,jdbcType=BIGINT} AS tenant_id,user_id,username,enabled,deleted
        FROM `${checked.userTable}` WHERE user_id=#{checked.userId,jdbcType=BIGINT} LIMIT 2 FOR SHARE
        </script>
        """)
    List<CurrentPlatformTenantQueryAuthorizer.UserLockRow> lockUser(
        @Param("scope") CurrentPlatformTenantQueryAuthorizer.CurrentHomeScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "id", javaType = Long.class),
        @Arg(column = "role_code", javaType = byte[].class, typeHandler = ByteArrayTypeHandler.class)})
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.auth.CurrentPlatformTenantQueryAuthorizer$CurrentHomeScope@requireRole(scope,roleId,roleCode)"/>
        /*tenant_summary_role_lock*/
        SELECT id,role_code FROM `${checked.roleTable}`
        WHERE id=#{roleId,jdbcType=BIGINT} AND role_code=#{roleCode,jdbcType=VARBINARY} LIMIT 2 FOR SHARE
        </script>
        """)
    List<CurrentPlatformTenantQueryAuthorizer.RoleLockRow> lockRole(
        @Param("scope") CurrentPlatformTenantQueryAuthorizer.CurrentHomeScope scope,
        @Param("roleId") Long roleId, @Param("roleCode") byte[] roleCode);
}
