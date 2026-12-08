package com.fms.auth;

import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.type.ByteArrayTypeHandler;
import org.apache.ibatis.type.IntegerTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LongTypeHandler;
import org.apache.ibatis.type.StringTypeHandler;

/** 本人当前资料及关联角色的原始联合查询；完整校验与动作授权由读取器另行落实。 */
@Mapper
interface TenantRolePermissionFactsMapper {
    String CURRENT_HOME_ROLES_SQL = """
        <script>
        <bind name="checkedScope" value="@com.fms.auth.CurrentTenantMemberReader$HomeUserReadScope@require(scope)"/>
        SELECT u.user_id,u.username,u.real_name,u.phone,u.email,u.role_codes,
               u.permissions_snapshot,u.data_scope_snapshot,
               u.enabled AS user_enabled,u.deleted AS user_deleted,u.created_by,
               r.id AS role_id,r.role_code,r.data_scope AS role_data_scope,
               r.permissions AS role_permissions,r.enabled AS role_enabled,r.revision AS role_revision
        FROM `${checkedScope.userTable}` u
        LEFT JOIN `${checkedScope.roleTable}` r
          ON JSON_CONTAINS(u.role_codes,
               JSON_QUOTE(CONVERT(r.role_code USING utf8mb4))) = 1
         AND r.role_code = CAST(CONVERT(r.role_code USING utf8mb4) AS BINARY)
        WHERE u.user_id = #{checkedScope.userId,jdbcType=BIGINT}
        ORDER BY r.role_code,r.id
        """;

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "real_name", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "phone", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "email", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "role_codes", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "permissions_snapshot", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "data_scope_snapshot", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "user_enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "user_deleted", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "created_by", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "role_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "role_code", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "role_data_scope", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "role_permissions", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "role_enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "role_revision", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class)
    })
    // 关联转换须保持原UTF-8字节，避免损坏编码经替换后误关联；完整角色校验仍由读取器负责。
    @Select(CURRENT_HOME_ROLES_SQL + "</script>")
    List<TenantRolePermissionFactsRow> selectCurrentHomeRoles(
        @Param("scope") CurrentTenantMemberReader.HomeUserReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "real_name", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "phone", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "email", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "role_codes", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "permissions_snapshot", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "data_scope_snapshot", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "user_enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "user_deleted", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "created_by", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "role_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "role_code", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "role_data_scope", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "role_permissions", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "role_enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "role_revision", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class)
    })
    @Select(CURRENT_HOME_ROLES_SQL + "FOR SHARE </script>")
    List<TenantRolePermissionFactsRow> selectCurrentHomeRolesForFieldRules(
        @Param("scope") CurrentTenantMemberReader.HomeUserReadScope scope);
}
