package com.fms.auth;

import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.type.ByteArrayTypeHandler;

/** 配置专用锁SQL；只有私有签发的定位/本人事实窗口可提供参数，不授业务权限。 */
@Mapper
interface WecomConfigurationAuthorizationMapper {
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.auth.CurrentWecomConfigurationAccess$Location@require(location)"/>
        SELECT tenant_code_key FROM fms_tenant_code_lock WHERE tenant_code_key=#{checked.codeKey,jdbcType=VARCHAR} LIMIT 2
        <choose><when test="checked.write">FOR UPDATE</when><otherwise>LOCK IN SHARE MODE</otherwise></choose>
        </script>
        """)
    List<String> lockCode(@Param("location") CurrentWecomConfigurationAccess.Location location);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column="fence_key",javaType=String.class),@Arg(column="fence_id",javaType=Long.class),
        @Arg(column="fence_code",javaType=String.class),@Arg(column="fence_status",javaType=String.class),
        @Arg(column="registry_id",javaType=Long.class),@Arg(column="registry_code",javaType=String.class),
        @Arg(column="retired_at",javaType=java.sql.Timestamp.class),@Arg(column="active_identity_count",javaType=Long.class)})
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.auth.CurrentWecomConfigurationAccess$Location@require(location)"/>
        SELECT f.fence_key,f.tenant_id AS fence_id,f.tenant_code AS fence_code,f.status AS fence_status,
          r.tenant_id AS registry_id,r.tenant_code AS registry_code,r.retired_at,
          (SELECT COUNT(*) FROM fms_tenant_identity_registry a
             WHERE a.tenant_code=f.tenant_code AND a.retired_at IS NULL) AS active_identity_count
        FROM fms_tenant_lifecycle_fence f LEFT JOIN fms_tenant_identity_registry r ON r.tenant_id=f.tenant_id
        WHERE f.fence_key=#{checked.fenceKey,jdbcType=VARCHAR} LIMIT 2
        <choose><when test="checked.write">FOR UPDATE</when><otherwise>LOCK IN SHARE MODE</otherwise></choose>
        </script>
        """)
    List<LifecycleRow> lockLifecycle(@Param("location") CurrentWecomConfigurationAccess.Location location);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column="tenant_id",javaType=Long.class),@Arg(column="user_id",javaType=Long.class),
        @Arg(column="username",javaType=byte[].class,typeHandler=ByteArrayTypeHandler.class),
        @Arg(column="enabled",javaType=Integer.class),@Arg(column="deleted",javaType=Integer.class)})
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.auth.CurrentWecomConfigurationAccess$ConfigGrant@requireHome(scope)"/>
        SELECT tenant_id,user_id,login_username AS username,enabled,deleted FROM identity_tenant_member
        WHERE tenant_id=#{checked.tenantId,jdbcType=BIGINT} AND user_id=#{checked.userId,jdbcType=BIGINT} LIMIT 2 FOR SHARE
        </script>
        """)
    List<UserRow> lockMember(@Param("scope") CurrentWecomConfigurationAccess.ConfigGrant scope);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column="tenant_id",javaType=Long.class),@Arg(column="user_id",javaType=Long.class),
        @Arg(column="username",javaType=byte[].class,typeHandler=ByteArrayTypeHandler.class),
        @Arg(column="enabled",javaType=Integer.class),@Arg(column="deleted",javaType=Integer.class)})
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.auth.CurrentWecomConfigurationAccess$ConfigGrant@requireHome(scope)"/>
        SELECT #{checked.tenantId,jdbcType=BIGINT} AS tenant_id,user_id,username,enabled,deleted
        FROM `${checked.userTable}` WHERE user_id=#{checked.userId,jdbcType=BIGINT} LIMIT 2 FOR SHARE
        </script>
        """)
    List<UserRow> lockUser(@Param("scope") CurrentWecomConfigurationAccess.ConfigGrant scope);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column="user_id",javaType=Long.class),
        @Arg(column="username",javaType=byte[].class,typeHandler=ByteArrayTypeHandler.class),
        @Arg(column="real_name",javaType=String.class),@Arg(column="enabled",javaType=Integer.class),@Arg(column="deleted",javaType=Integer.class)})
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.auth.CurrentWecomConfigurationAccess$ConfigGrant@requireHome(scope)"/>
        SELECT user_id,username,real_name,enabled,deleted
        FROM `${checked.userTable}` WHERE user_id=#{checked.userId,jdbcType=BIGINT} LIMIT 2
        </script>
        """)
    List<AuditUserRow> auditUser(@Param("scope") CurrentWecomConfigurationAccess.ConfigGrant scope);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column="id",javaType=Long.class),
        @Arg(column="role_code",javaType=byte[].class,typeHandler=ByteArrayTypeHandler.class)})
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.auth.CurrentWecomConfigurationAccess$ConfigGrant@requireRole(scope,roleId,roleCode)"/>
        SELECT id,role_code FROM `${checked.roleTable}`
        WHERE id=#{roleId,jdbcType=BIGINT} AND role_code=#{roleCode,jdbcType=VARBINARY} LIMIT 2 FOR SHARE
        </script>
        """)
    List<RoleRow> lockRole(@Param("scope") CurrentWecomConfigurationAccess.ConfigGrant scope,
        @Param("roleId") Long roleId,@Param("roleCode") byte[] roleCode);

    record LifecycleRow(String key,Long fenceId,String fenceCode,String status,Long registryId,String registryCode,
        java.sql.Timestamp retiredAt,Long activeIdentityCount) {}
    record UserRow(Long tenantId,Long userId,byte[] username,Integer enabled,Integer deleted) {}
    record AuditUserRow(Long userId,byte[] username,String realName,Integer enabled,Integer deleted) {}
    record RoleRow(Long id,byte[] code) {}
}
