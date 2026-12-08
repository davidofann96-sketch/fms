package com.fms.role;

import com.fms.tenant.TenantTableRouteService;
import java.util.List;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.type.ByteArrayTypeHandler;
import org.apache.ibatis.type.IntegerTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LongTypeHandler;
import org.apache.ibatis.type.StringTypeHandler;

/** 普通角色管理只访问当前已授权企业的固定角色表及其用户引用。 */
@Mapper
interface TenantRoleManagementMapper {
    record RoleListRow(Long roleId, byte[] roleCode, String roleName, String dataScope, String permissions,
            Integer preset, Integer enabled, Long revision, String remark, Long memberCount) {
        RoleResponse toResponse(String tenantCode) {
            if (memberCount == null || memberCount < 0) {
                throw new com.fms.tenant.TenantLifecycleFenceException("角色关联人数来源不可核");
            }
            var role = new TenantRoleManagementRow(roleId, roleCode, roleName, dataScope, permissions, preset, enabled,
                revision, remark).toRecord(tenantCode);
            return new RoleResponse(role, memberCount);
        }
    }

    default List<RoleListRow> findAll(TenantTableRouteService.RoleManageScope scope) {
        scope.beforeSql();
        TenantTableRouteService.RoleManageScope.requireForListSql(scope);
        try {
            return selectAll(scope);
        } finally {
            scope.afterSql();
        }
    }

    default List<TenantRoleManagementRow> findById(TenantTableRouteService.RoleManageScope scope, long roleId) {
        return withSql(scope, () -> selectById(scope, roleId));
    }

    default List<TenantRoleManagementRow> findCandidateById(TenantTableRouteService.RoleManageScope scope, long roleId) {
        return withSql(scope, () -> selectCandidateById(scope, roleId));
    }

    default List<TenantRoleManagementRow> findByCode(TenantTableRouteService.RoleManageScope scope, byte[] roleCode) {
        return withSql(scope, () -> selectByCode(scope, roleCode));
    }

    default int insert(TenantTableRouteService.RoleManageScope scope, String roleCode, String roleName,
        DataScope dataScope, String permissionsJson, boolean preset, boolean enabled) {
        return insert(scope, roleCode, roleName, dataScope, permissionsJson, preset, enabled, null);
    }

    default int insert(TenantTableRouteService.RoleManageScope scope, String roleCode, String roleName,
        DataScope dataScope, String permissionsJson, boolean preset, boolean enabled, String remark) {
        return withSql(scope, () -> insertSql(scope, roleCode.getBytes(java.nio.charset.StandardCharsets.UTF_8),
            roleName, dataScope.name(), permissionsJson, preset, enabled, remark));
    }

    default int update(TenantTableRouteService.RoleManageScope scope, RoleRecord role, String permissionsJson,
            long expectedRevision) {
        return withSql(scope, () -> updateSql(scope, role.roleId(), role.roleName(), role.dataScope().name(),
            permissionsJson, role.preset(), role.enabled(), expectedRevision));
    }

    default int updateBasic(TenantTableRouteService.RoleManageScope scope, RoleRecord role, long expectedRevision) {
        return withSql(scope, () -> updateBasicSql(scope, role.roleId(), role.roleName(), role.remark(), expectedRevision));
    }

    default int delete(TenantTableRouteService.RoleManageScope scope, long roleId, long revision) {
        return withSql(scope, () -> deleteSql(scope, roleId, revision));
    }

    record UserRoleReference(Long userId, Integer enabled, Integer deleted) {
        public UserRoleReference {
            if (userId == null || userId <= 0 || enabled == null || (enabled != 0 && enabled != 1)
                    || deleted == null || (deleted != 0 && deleted != 1)) {
                throw new com.fms.tenant.TenantLifecycleFenceException("角色关联成员事实不可核");
            }
        }
    }

    default List<UserRoleReference> lockUserReferences(TenantTableRouteService.RoleManageScope scope, String roleCode) {
        return withSql(scope, () -> selectUserReferences(scope, roleCode));
    }

    private static <T> T withSql(TenantTableRouteService.RoleManageScope scope, Supplier<T> operation) {
        scope.beforeSql();
        TenantTableRouteService.RoleManageScope.requireForSql(scope);
        try {
            return operation.get();
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "role_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "role_code", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "role_name", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "data_scope", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "permissions", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "preset", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "revision", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "remark", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "member_count", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class)
    })
    @Select("""
        <script>
        WITH members AS (
            SELECT user_id, login_username, enabled, deleted FROM `${scope.listMemberTable}`
            WHERE tenant_id = #{scope.tenantId,jdbcType=BIGINT}
        ), profiles AS (
            SELECT user_id, username, enabled, deleted, role_codes FROM `${scope.listUserTable}`
        ), known_codes AS (
            SELECT COALESCE(JSON_ARRAYAGG(CONVERT(role_code USING utf8mb4)), JSON_ARRAY()) AS codes
            FROM `${scope.listRoleTable}`
        ), source_check AS (
            SELECT NOT EXISTS (
                SELECT 1 FROM members m LEFT JOIN profiles u ON u.user_id = m.user_id
                LEFT JOIN `${scope.listIdentityTable}` i ON i.user_id = m.user_id
                WHERE m.user_id IS NULL OR m.user_id &lt;= 0 OR u.user_id IS NULL OR i.user_id IS NULL
                   OR m.login_username IS NULL OR LENGTH(m.login_username) NOT BETWEEN 1 AND 256
                   OR m.enabled IS NULL OR m.enabled NOT IN (0,1) OR m.deleted IS NULL OR m.deleted NOT IN (0,1)
                   OR NOT (m.login_username &lt;=> u.username AND m.enabled &lt;=> u.enabled AND m.deleted &lt;=> u.deleted)
            ) AND NOT EXISTS (
                SELECT 1 FROM profiles u LEFT JOIN members m ON m.user_id = u.user_id
                WHERE m.user_id IS NULL
            ) AND NOT EXISTS (
                SELECT 1 FROM profiles u CROSS JOIN known_codes k WHERE u.deleted = 0
                AND (u.role_codes IS NULL OR JSON_TYPE(u.role_codes) &lt;> 'ARRAY'
                    OR JSON_CONTAINS(k.codes, u.role_codes) &lt;> 1)
            ) AS valid
        )
        SELECT r.id AS role_id, r.role_code, r.role_name, r.data_scope, r.permissions, r.preset, r.enabled, r.revision,
               r.remark, CASE WHEN c.valid = 0 THEN -1 ELSE (
                   SELECT COUNT(*) FROM profiles u WHERE u.deleted = 0
                   AND JSON_CONTAINS(u.role_codes, JSON_QUOTE(CONVERT(r.role_code USING utf8mb4))) = 1
               ) END AS member_count
        FROM source_check c LEFT JOIN `${scope.listRoleTable}` r ON c.valid = 1
        WHERE c.valid = 0 OR r.id IS NOT NULL
        ORDER BY r.id
        </script>
        """)
    List<RoleListRow> selectAll(@Param("scope") TenantTableRouteService.RoleManageScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "role_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "role_code", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "role_name", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "data_scope", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "permissions", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "preset", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "revision", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "remark", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class)
    })
    @Select("""
        <script>
        SELECT id AS role_id, role_code, role_name, data_scope, permissions, preset, enabled, revision, remark
        FROM `${scope.roleTable}`
        WHERE id = #{roleId,jdbcType=BIGINT}
        LIMIT 2 FOR UPDATE
        </script>
        """)
    List<TenantRoleManagementRow> selectById(@Param("scope") TenantTableRouteService.RoleManageScope scope,
        @Param("roleId") long roleId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "role_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "role_code", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "role_name", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "data_scope", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "permissions", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "preset", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "revision", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "remark", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class)
    })
    @Select("""
        <script>
        SELECT id AS role_id, role_code, role_name, data_scope, permissions, preset, enabled, revision, remark
        FROM `${scope.roleTable}` WHERE id=#{roleId,jdbcType=BIGINT} LIMIT 2
        </script>
        """)
    List<TenantRoleManagementRow> selectCandidateById(@Param("scope") TenantTableRouteService.RoleManageScope scope,
        @Param("roleId") long roleId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "role_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "role_code", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "role_name", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "data_scope", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "permissions", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "preset", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "revision", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "remark", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class)
    })
    @Select("""
        <script>
        SELECT id AS role_id, role_code, role_name, data_scope, permissions, preset, enabled, revision, remark
        FROM `${scope.roleTable}`
        WHERE role_code = #{roleCode,jdbcType=VARBINARY}
        LIMIT 2 FOR SHARE
        </script>
        """)
    List<TenantRoleManagementRow> selectByCode(@Param("scope") TenantTableRouteService.RoleManageScope scope,
        @Param("roleCode") byte[] roleCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        INSERT INTO `${scope.roleTable}`
          (role_code, role_name, data_scope, permissions, preset, enabled, revision, remark)
        VALUES (#{roleCode,jdbcType=VARBINARY}, #{roleName,jdbcType=LONGVARCHAR}, #{dataScope,jdbcType=VARCHAR},
                CAST(#{permissionsJson,jdbcType=LONGVARCHAR} AS JSON), #{preset,jdbcType=TINYINT}, #{enabled,jdbcType=TINYINT}, 1, #{remark,jdbcType=LONGVARCHAR})
        </script>
        """)
    int insertSql(@Param("scope") TenantTableRouteService.RoleManageScope scope,
        @Param("roleCode") byte[] roleCode, @Param("roleName") String roleName,
        @Param("dataScope") String dataScope, @Param("permissionsJson") String permissionsJson,
        @Param("preset") boolean preset, @Param("enabled") boolean enabled, @Param("remark") String remark);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        UPDATE `${scope.roleTable}`
        SET role_name=#{roleName,jdbcType=LONGVARCHAR}, data_scope=#{dataScope,jdbcType=VARCHAR},
            permissions=CAST(#{permissionsJson,jdbcType=LONGVARCHAR} AS JSON),
            preset=#{preset,jdbcType=TINYINT}, enabled=#{enabled,jdbcType=TINYINT}, revision=revision+1
        WHERE id=#{roleId,jdbcType=BIGINT} AND revision=#{expectedRevision,jdbcType=BIGINT}
        </script>
        """)
    int updateSql(@Param("scope") TenantTableRouteService.RoleManageScope scope,
        @Param("roleId") long roleId, @Param("roleName") String roleName,
        @Param("dataScope") String dataScope, @Param("permissionsJson") String permissionsJson,
        @Param("preset") boolean preset, @Param("enabled") boolean enabled,
        @Param("expectedRevision") long expectedRevision);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        UPDATE `${scope.roleTable}`
        SET role_name=#{roleName,jdbcType=LONGVARCHAR}, remark=#{remark,jdbcType=LONGVARCHAR}, revision=revision+1
        WHERE id=#{roleId,jdbcType=BIGINT} AND revision=#{expectedRevision,jdbcType=BIGINT}
        </script>
        """)
    int updateBasicSql(@Param("scope") TenantTableRouteService.RoleManageScope scope, @Param("roleId") long roleId,
        @Param("roleName") String roleName, @Param("remark") String remark, @Param("expectedRevision") long expectedRevision);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        <script>
        DELETE FROM `${scope.roleTable}` WHERE id=#{roleId,jdbcType=BIGINT} AND revision=#{revision,jdbcType=BIGINT}
        </script>
        """)
    int deleteSql(@Param("scope") TenantTableRouteService.RoleManageScope scope,
        @Param("roleId") long roleId, @Param("revision") long revision);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "deleted", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class)
    })
    @Select("""
        <script>
        SELECT u.user_id, u.enabled, u.deleted FROM `${scope.userTable}` u
        WHERE u.role_codes IS NOT NULL
          AND JSON_CONTAINS(u.role_codes, JSON_QUOTE(#{roleCode,jdbcType=VARCHAR})) = 1
        ORDER BY u.user_id FOR UPDATE
        </script>
        """)
    List<UserRoleReference> selectUserReferences(@Param("scope") TenantTableRouteService.RoleManageScope scope,
        @Param("roleCode") String roleCode);
}
