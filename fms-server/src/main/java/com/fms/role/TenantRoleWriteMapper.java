package com.fms.role;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LongTypeHandler;
import org.apache.ibatis.type.ByteArrayTypeHandler;
import java.util.List;

/** 企业创建期间仅插入固定预置角色，不提供通用角色更新能力。 */
@Mapper
interface TenantRoleWriteMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedContext" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        INSERT INTO `${checkedContext.roleTable}`
          (role_code, role_name, data_scope, permissions, preset, enabled, revision)
        VALUES (#{roleCodeBytes,jdbcType=VARBINARY}, #{roleName,jdbcType=LONGVARCHAR},
                #{dataScope,jdbcType=VARCHAR}, CAST(#{permissionsJson,jdbcType=VARCHAR} AS JSON),
                #{preset,jdbcType=TINYINT}, #{enabled,jdbcType=TINYINT}, 1)
        </script>
        """)
    int insertProvisioningPresetRole(
        @Param("context") com.fms.tenant.TenantService.ProvisioningContext context,
        @Param("roleCodeBytes") byte[] roleCodeBytes,
        @Param("roleName") String roleName,
        @Param("dataScope") String dataScope,
        @Param("permissionsJson") String permissionsJson,
        @Param("preset") boolean preset,
        @Param("enabled") boolean enabled
    );

    record PresetRoleIdentity(Long roleId, byte[] roleCode, Long revision) {
        public PresetRoleIdentity { roleCode = roleCode == null ? null : roleCode.clone(); }
        @Override public byte[] roleCode() { return roleCode == null ? null : roleCode.clone(); }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "role_code", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "revision", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class)
    })
    @Select("""
        <script>
        <bind name="checkedContext" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        SELECT id,role_code,revision FROM `${checkedContext.roleTable}`
        WHERE role_code=#{roleCode,jdbcType=VARBINARY}
          AND BINARY role_name=BINARY #{roleName,jdbcType=VARCHAR}
          AND BINARY data_scope=BINARY #{dataScope,jdbcType=VARCHAR}
          AND permissions=CAST(#{permissionsJson,jdbcType=VARCHAR} AS JSON)
          AND preset=1 AND enabled=1 LIMIT 2 FOR UPDATE
        </script>
        """)
    List<PresetRoleIdentity> lockProvisionedRole(@Param("context") com.fms.tenant.TenantService.ProvisioningContext context,
        @Param("roleCode") byte[] roleCode, @Param("roleName") String roleName,
        @Param("dataScope") String dataScope, @Param("permissionsJson") String permissionsJson);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedContext" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        INSERT INTO `${checkedContext.roleFieldPermissionTable}` (role_id,resource_code,field_code,access_level,revision)
        VALUES (#{roleId,jdbcType=BIGINT},#{resource,jdbcType=VARBINARY},#{field,jdbcType=VARBINARY},
            #{level,jdbcType=VARCHAR},1)
        </script>
        """)
    int insertProvisioningFieldRule(@Param("context") com.fms.tenant.TenantService.ProvisioningContext context,
        @Param("roleId") long roleId, @Param("resource") byte[] resource, @Param("field") byte[] field,
        @Param("level") String level);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "role_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "resource_code", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "field_code", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "access_level", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = org.apache.ibatis.type.StringTypeHandler.class),
        @Arg(column = "revision", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class)
    })
    @Select("""
        <script>
        <bind name="checkedContext" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        SELECT role_id,resource_code,field_code,access_level,revision
        FROM `${checkedContext.roleFieldPermissionTable}` WHERE role_id=#{roleId,jdbcType=BIGINT}
        ORDER BY resource_code,field_code FOR UPDATE
        </script>
        """)
    List<TenantRoleFieldPermissionWriteMapper.Row> readProvisionedFieldRules(
        @Param("context") com.fms.tenant.TenantService.ProvisioningContext context, @Param("roleId") long roleId);
}
