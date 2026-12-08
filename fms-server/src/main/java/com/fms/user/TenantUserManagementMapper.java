package com.fms.user;

import com.fms.auth.IdentityTenantMembershipRow;
import com.fms.role.DataScope;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.type.ByteArrayTypeHandler;
import org.apache.ibatis.type.IntegerTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LongTypeHandler;
import org.apache.ibatis.type.StringTypeHandler;

/** 用户管理固定投影及创建写入；身份写入只接受创建动作的窄范围。 */
@Mapper
interface TenantUserManagementMapper {
    record UserCreateExistingFacts(Long activeCount, Integer usernameExists, Integer phoneExists) {
        public UserCreateExistingFacts {
            if (activeCount == null || activeCount < 0 || usernameExists == null
                || (usernameExists != 0 && usernameExists != 1) || phoneExists == null
                || (phoneExists != 0 && phoneExists != 1)) {
                throw new IllegalArgumentException("用户创建前置事实无效");
            }
        }
    }

    record RoleScopeFact(byte[] roleCodeBytes, String dataScope, Integer enabled, Long revision,
        String permissionsJson, String roleName) {
        public RoleScopeFact {
            if (roleCodeBytes == null || roleCodeBytes.length == 0 || dataScope == null || enabled == null
                || (enabled != 0 && enabled != 1) || (revision != null && revision <= 0)
                || permissionsJson == null || permissionsJson.isBlank()) {
                throw new IllegalArgumentException("用户创建角色事实无效");
            }
            roleCodeBytes = roleCodeBytes.clone();
        }
        public RoleScopeFact(byte[] roleCodeBytes, String dataScope) {
            this(roleCodeBytes, dataScope, 1, 1L);
        }
        public RoleScopeFact(byte[] roleCodeBytes, String dataScope, Integer enabled, Long revision) {
            this(roleCodeBytes, dataScope, enabled, revision, "[]");
        }
        public RoleScopeFact(byte[] roleCodeBytes, String dataScope, Integer enabled, Long revision, String permissionsJson) {
            this(roleCodeBytes, dataScope, enabled, revision, permissionsJson, null);
        }
        @Override public byte[] roleCodeBytes() { return roleCodeBytes.clone(); }
    }

    record UserResetMemberFact(Long tenantId, Long userId, byte[] usernameBytes, Integer enabled, Integer deleted) {
        public UserResetMemberFact {
            if (tenantId == null || tenantId <= 0 || userId == null || userId <= 0 || usernameBytes == null
                || enabled == null || (enabled != 0 && enabled != 1) || deleted == null
                || (deleted != 0 && deleted != 1)) {
                throw new IllegalArgumentException("用户重置成员事实无效");
            }
            usernameBytes = usernameBytes.clone();
        }
        @Override public byte[] usernameBytes() { return usernameBytes.clone(); }
    }

    record UserResetTenantFact(Long userId, byte[] usernameBytes, Integer enabled) {
        public UserResetTenantFact {
            if (userId == null || userId <= 0 || enabled == null || (enabled != 0 && enabled != 1)) {
                throw new IllegalArgumentException("用户重置企业用户事实无效");
            }
            if (usernameBytes != null) usernameBytes = usernameBytes.clone();
            TenantUserManagementRow.decodeUsername(usernameBytes);
        }
        @Override public byte[] usernameBytes() { return usernameBytes.clone(); }
        String username() { return TenantUserManagementRow.decodeUsername(usernameBytes); }
    }

    record TenantAdminResetUserFact(Long userId, byte[] usernameBytes, String roleCodesJson,
        Integer enabled, Integer deleted) {
        public TenantAdminResetUserFact {
            if (userId == null || userId <= 0 || enabled == null || (enabled != 0 && enabled != 1)
                || deleted == null || (deleted != 0 && deleted != 1)) {
                throw new IllegalArgumentException("初始管理员企业用户事实无效");
            }
            if (usernameBytes != null) usernameBytes = usernameBytes.clone();
            TenantUserManagementRow.decodeUsername(usernameBytes);
        }
        @Override public byte[] usernameBytes() { return usernameBytes.clone(); }
        String username() { return TenantUserManagementRow.decodeUsername(usernameBytes); }
    }

    record TenantAdminResetRoleFact(byte[] roleCodeBytes, Integer enabled) {
        public TenantAdminResetRoleFact {
            if (roleCodeBytes == null || enabled == null || (enabled != 0 && enabled != 1)) {
                throw new IllegalArgumentException("初始管理员角色事实无效");
            }
            roleCodeBytes = roleCodeBytes.clone();
        }
        @Override public byte[] roleCodeBytes() { return roleCodeBytes.clone(); }
    }

    record UserResetCredentialState(Long userId, Integer forceChangePassword, Integer loginFailCount,
        String lockedUntilIso, String passwordChangedAtIso) {
        public UserResetCredentialState {
            if (userId == null || userId <= 0 || forceChangePassword == null
                || (forceChangePassword != 0 && forceChangePassword != 1)
                || loginFailCount == null || loginFailCount < 0) {
                throw new IllegalArgumentException("用户重置认证状态无效");
            }
        }
    }

    record TenantAdminResetHomeFact(Long userId, String defaultTenantCode) {
        public TenantAdminResetHomeFact {
            if (userId == null || userId <= 0) throw new IllegalArgumentException("初始管理员默认企业事实无效");
        }
    }

    final class CredentialResetRow {
        private final long userId;
        private final String encodedPassword;
        private final String passwordChangedAtIso;

        CredentialResetRow(long userId, String encodedPassword, String passwordChangedAtIso) {
            if (userId <= 0 || encodedPassword == null || encodedPassword.isBlank()
                || passwordChangedAtIso == null || passwordChangedAtIso.isBlank()) {
                throw new IllegalArgumentException("用户凭据重置写入事实无效");
            }
            this.userId = userId;
            this.encodedPassword = encodedPassword;
            this.passwordChangedAtIso = passwordChangedAtIso;
        }

        public long getUserId() { return userId; }
        public String getEncodedPassword() { return encodedPassword; }
        public String getPasswordChangedAtIso() { return passwordChangedAtIso; }
        @Override public String toString() { return "CredentialResetRow[凭据与时间事实不回显]"; }
    }

    final class CredentialCreateRow {
        private Long userId;
        private final String encodedPassword;
        private final byte[] loginUsername;
        private final byte[] loginPhone;
        private final byte[] loginEmail;

        CredentialCreateRow(String encodedPassword) {
            this(encodedPassword, null);
        }

        CredentialCreateRow(String encodedPassword, byte[] loginUsername) {
            this(encodedPassword, loginUsername, null, null);
        }

        CredentialCreateRow(String encodedPassword, byte[] loginUsername, byte[] loginPhone, byte[] loginEmail) {
            if (encodedPassword == null || encodedPassword.isBlank()) {
                throw new IllegalArgumentException("新认证凭据无效");
            }
            if (loginUsername != null) {
                String name = new String(loginUsername, java.nio.charset.StandardCharsets.US_ASCII);
                if (!name.matches("[A-Za-z0-9_]{1,64}")
                    || !java.util.Arrays.equals(loginUsername, name.getBytes(java.nio.charset.StandardCharsets.US_ASCII))) {
                    throw new IllegalArgumentException("新全局用户名无效");
                }
            }
            this.encodedPassword = encodedPassword;
            this.loginUsername = loginUsername == null ? null : loginUsername.clone();
            this.loginPhone = loginPhone == null ? null : loginPhone.clone();
            this.loginEmail = loginEmail == null ? null : loginEmail.clone();
        }

        public Long getUserId() { return userId; }
        public void setUserId(Long userId) { this.userId = userId; }
        public String getEncodedPassword() { return encodedPassword; }
        public byte[] getLoginUsername() {
            if (loginUsername == null) throw new IllegalStateException("新认证身份缺少全局用户名");
            return loginUsername.clone();
        }
        public String getLoginNormalizationVersion() { return com.fms.auth.LoginIdentityKeys.CURRENT_VERSION; }
        public byte[] getLoginPhone() { return loginPhone == null ? null : loginPhone.clone(); }
        public byte[] getLoginEmail() { return loginEmail == null ? null : loginEmail.clone(); }
        @Override public String toString() { return "CredentialCreateRow[凭据不回显]"; }
    }

    record EditAuditIdentityState(Long userId, Integer forceChangePassword) {
        public EditAuditIdentityState {
            if (userId == null || userId <= 0 || forceChangePassword == null
                || (forceChangePassword != 0 && forceChangePassword != 1)) {
                throw new IllegalArgumentException("用户编辑审计身份事实无效");
            }
        }
    }
    record RoleCodeFact(byte[] roleCodeBytes, String dataScope, Integer enabled, Long revision, String permissionsJson) {
        public RoleCodeFact(byte[] roleCodeBytes, String dataScope, Integer enabled, Long revision) {
            this(roleCodeBytes, dataScope, enabled, revision, null);
        }
        public RoleCodeFact {
            if (roleCodeBytes == null || dataScope == null || enabled == null || (enabled != 0 && enabled != 1)
                || (revision != null && revision <= 0)) throw new IllegalArgumentException("企业角色编码事实无效");
            roleCodeBytes = roleCodeBytes.clone();
        }
        @Override public byte[] roleCodeBytes() { return roleCodeBytes.clone(); }
    }

    default List<TenantUserManagementRow> selectVisibleUsers(TenantTableRouteService.UserManageScope scope) {
        return withSql(scope, () -> selectVisibleUsersSql(scope));
    }

    default TenantUserManagementRow selectVisibleUser(TenantTableRouteService.UserManageScope scope, long userId) {
        return withSql(scope, () -> selectVisibleUserSql(scope, userId, false));
    }

    default TenantUserManagementRow selectVisibleUserForUpdate(TenantTableRouteService.UserManageScope scope, long userId) {
        return withSql(scope, () -> selectVisibleUserSql(scope, userId, true));
    }

    default List<TenantMemberViewRow> selectMemberPage(TenantTableRouteService.UserManageScope scope,
        String keyword, String roleCode, Boolean enabled, long offset, int limit) {
        if (offset < 0 || limit < 1 || limit > 100) throw new IllegalArgumentException("成员分页参数无效");
        verifiedMemberCount(scope, null);
        return withSql(scope, () -> selectMemberPageSql(scope, keyword, roleCode, enabled, offset, limit));
    }

    default long countMemberPage(TenantTableRouteService.UserManageScope scope,
        String keyword, String roleCode, Boolean enabled) {
        long visible = verifiedMemberCount(scope, null);
        if ((keyword == null || keyword.isEmpty()) && (roleCode == null || roleCode.isEmpty()) && enabled == null) {
            return visible;
        }
        return withSql(scope, () -> countMemberPageSql(scope, keyword, roleCode, enabled));
    }

    default TenantMemberViewRow selectMemberDetail(TenantTableRouteService.UserManageScope scope, long userId) {
        if (userId <= 0) throw new IllegalArgumentException("成员编号无效");
        if (verifiedMemberCount(scope, userId) == 0) return null;
        TenantMemberViewRow row = withSql(scope, () -> selectMemberDetailSql(scope, userId));
        if (row == null || row.userId() != userId) throw new TenantLifecycleFenceException("本企成员详情不可核");
        return row;
    }

    default long countMemberOccupancy(TenantTableRouteService.UserManageScope scope) {
        if (scope == null || scope.getDataScope() != DataScope.ALL) {
            throw new TenantLifecycleFenceException("全企成员容量需全企查看范围");
        }
        long occupied = verifiedMemberCount(scope, null);
        if (scope.getDataScope() != DataScope.ALL) throw new TenantLifecycleFenceException("全企成员查看范围已变化");
        return occupied;
    }

    private long verifiedMemberCount(TenantTableRouteService.UserManageScope scope, Long userId) {
        return requireConsistentMemberCount(withSql(scope, () -> countConsistentMembersSql(scope, userId)));
    }

    default long countCreateOccupancy(TenantTableRouteService.UserManageScope scope) {
        return requireConsistentMemberCount(withSql(scope, () -> countCreateOccupancySql(scope)));
    }

    private static long requireConsistentMemberCount(Long count) {
        if (count == null) throw new TenantLifecycleFenceException("本企成员与用户资料不一致");
        return count;
    }

    default List<UserExportRow> selectExportRows(TenantTableRouteService.UserManageScope scope,
        String keyword, String roleCode, Boolean enabled, List<Long> selectedIds, int limit, boolean phoneAll, boolean phoneSelf) {
        if (limit <= 0) throw new IllegalArgumentException("用户导出读取上限必须为正数");
        return withSql(scope, () -> selectExportRowsSql(scope, keyword, roleCode, enabled, selectedIds, limit, phoneAll, phoneSelf));
    }

    default Long selectDeletedUserRevision(TenantTableRouteService.UserManageScope scope, long userId, int enabled) {
        return withSql(scope, () -> selectDeletedUserRevisionSql(scope, userId, enabled));
    }

    default List<String> selectCreateConfiguration(TenantTableRouteService.UserManageScope scope) {
        if (scope == null) throw new IllegalArgumentException("用户创建配置范围不能为空");
        scope.beforeSql();
        TenantTableRouteService.UserManageScope.requireForConfigurationSql(scope);
        try {
            return selectCreateConfigurationSql(scope);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select({
        "<script>",
        "SELECT config_json FROM ${scope.tenantConfigTable} WHERE id = 1 LIMIT 2",
        "</script>"
    })
    List<String> selectCreateConfigurationSql(@Param("scope") TenantTableRouteService.UserManageScope scope);

    default UserCreateExistingFacts selectCreateExistingFacts(TenantTableRouteService.UserManageScope scope,
        byte[] usernameBytes, String phone, boolean phoneProvided) {
        return withSql(scope, () -> selectCreateExistingFactsSql(scope, usernameBytes, phone, phoneProvided ? 1 : 0));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "active_count", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(column = "username_exists", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class),
        @Arg(column = "phone_exists", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class)
    })
    @Select({
        "<script>",
        "<bind name='checkedScope' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForSql(scope)'/>",
        "SELECT COUNT(*) AS active_count,",
        "COALESCE(MAX(username = #{usernameBytes,jdbcType=VARBINARY}), 0) AS username_exists,",
        "COALESCE(MAX(CASE WHEN #{phoneProvided,jdbcType=TINYINT} = 1",
        "AND BINARY phone = BINARY #{phone,jdbcType=LONGVARCHAR} THEN 1 ELSE 0 END), 0) AS phone_exists",
        "FROM ${scope.userTable} WHERE deleted = 0",
        "</script>"
    })
    UserCreateExistingFacts selectCreateExistingFactsSql(
        @Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("usernameBytes") byte[] usernameBytes, @Param("phone") String phone,
        @Param("phoneProvided") int phoneProvided);

    default int selectActiveMemberAliasCount(TenantTableRouteService.UserManageScope scope,
        long tenantId, byte[] usernameBytes) {
        return withIdentitySql(scope, () -> selectActiveMemberAliasCountSql(scope, tenantId, usernameBytes));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select({
        "<script>",
        "<bind name='checkedScope' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForIdentitySql(scope)'/>",
        "SELECT COUNT(*) FROM ${scope.memberTable}",
        "WHERE tenant_id = #{tenantId,jdbcType=BIGINT} AND login_username = #{usernameBytes,jdbcType=VARBINARY}",
        "AND deleted = 0",
        "</script>"
    })
    int selectActiveMemberAliasCountSql(@Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("tenantId") long tenantId, @Param("usernameBytes") byte[] usernameBytes);

    default List<RoleScopeFact> selectCreateRoleScopeFacts(
        TenantTableRouteService.UserManageScope scope, List<byte[]> roleCodes) {
        if (roleCodes == null || roleCodes.isEmpty()) throw new IllegalArgumentException("角色编码不能为空");
        return withSql(scope, () -> selectCreateRoleScopeFactsSql(scope, roleCodes));
    }

    default List<RoleScopeFact> listAssignableRoleFacts(TenantTableRouteService.UserManageScope scope) {
        return withSql(scope, () -> selectCreateRoleScopeFactsSql(scope, null));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "role_code", javaType = byte[].class, jdbcType = JdbcType.VARBINARY,
            typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "data_scope", javaType = String.class, jdbcType = JdbcType.VARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class),
        @Arg(column = "revision", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(column = "permissions", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(column = "role_name", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR,
            typeHandler = StringTypeHandler.class)
    })
    @Select({
        "<script>",
        "<bind name='checkedScope' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForRoleBindingSql(scope)'/>",
        "SELECT role_code, data_scope, enabled, revision, permissions, role_name FROM ${checkedScope.roleBindingTable}",
        "<choose>",
        "<when test='roleCodes != null'>WHERE role_code IN",
        "<foreach collection='roleCodes' item='roleCode' open='(' separator=',' close=')'>#{roleCode,jdbcType=VARBINARY}</foreach>",
        "</when><otherwise>WHERE enabled = 1</otherwise></choose>",
        "ORDER BY id FOR UPDATE",
        "</script>"
    })
    List<RoleScopeFact> selectCreateRoleScopeFactsSql(
        @Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("roleCodes") List<byte[]> roleCodes);

    default int insertCredentialIdentity(TenantTableRouteService.UserManageScope scope, CredentialCreateRow row) {
        if (scope == null || row == null) throw new IllegalArgumentException("认证身份创建事实不能为空");
        scope.beforeSql();
        try {
            return insertCredentialIdentitySql(scope, row);
        } finally {
            scope.afterSql();
        }
    }

    default int selectGlobalUsernameExists(TenantTableRouteService.UserManageScope scope, byte[] username) {
        if (scope == null || username == null || username.length == 0) {
            throw new IllegalArgumentException("全局用户名核验事实缺失");
        }
        scope.beforeSql();
        try {
            Integer exists = selectGlobalUsernameExistsSql(scope, username);
            if (exists == null || (exists != 0 && exists != 1)) {
                throw new IllegalStateException("全局用户名核验结果无效");
            }
            return exists;
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select({
        "<script>",
        "<bind name='checkedScope' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForCredentialCreateSql(scope)'/>",
        "SELECT EXISTS(SELECT 1 FROM platform_identity_user WHERE login_username=#{username,jdbcType=VARBINARY})",
        "</script>"
    })
    Integer selectGlobalUsernameExistsSql(@Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("username") byte[] username);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE,
        useGeneratedKeys = true, keyProperty = "row.userId")
    @Insert({
        "<script>",
        "<bind name='checkedScope' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForCredentialCreateSql(scope)'/>",
        "INSERT INTO platform_identity_user",
        "(password_hash, force_change_password, password_changed_at_iso, login_fail_count, locked_until_iso, default_tenant_code, login_username, login_phone_key, login_email_key, login_normalization_version)",
        "VALUES (#{row.encodedPassword,jdbcType=LONGVARCHAR}, 1, NULL, 0, NULL, #{scope.tenantCode,jdbcType=VARCHAR}, #{row.loginUsername,jdbcType=VARBINARY}, #{row.loginPhone,jdbcType=VARBINARY}, #{row.loginEmail,jdbcType=VARBINARY}, #{row.loginNormalizationVersion,jdbcType=VARCHAR})",
        "</script>"
    })
    int insertCredentialIdentitySql(@Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("row") CredentialCreateRow row);

    default int insertMemberIdentity(TenantTableRouteService.UserManageScope scope,
        long tenantId, long userId, byte[] usernameBytes) {
        return withIdentitySql(scope, () -> insertMemberIdentitySql(scope, tenantId, userId, usernameBytes));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert({
        "<script>",
        "<bind name='checkedScope' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForIdentitySql(scope)'/>",
        "INSERT INTO ${scope.memberTable} (tenant_id, user_id, login_username, enabled, deleted)",
        "VALUES (#{tenantId,jdbcType=BIGINT}, #{userId,jdbcType=BIGINT}, #{usernameBytes,jdbcType=VARBINARY}, 1, 0)",
        "</script>"
    })
    int insertMemberIdentitySql(@Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("tenantId") long tenantId, @Param("userId") long userId,
        @Param("usernameBytes") byte[] usernameBytes);

    default int insertTenantUser(TenantTableRouteService.UserManageScope scope, long userId,
        byte[] usernameBytes, String realName, String phone, String email,
        String roleCodesJson, String dataScopeSnapshot, long createdBy) {
        int affected = withSql(scope, () -> insertTenantUserSql(scope, userId, usernameBytes,
            realName, phone, email, roleCodesJson, dataScopeSnapshot, createdBy));
        if (affected == 1 && !Integer.valueOf(1).equals(withSql(scope, () -> countCreatedUserSql(scope, userId,
            usernameBytes, realName, phone, email, roleCodesJson, dataScopeSnapshot, createdBy)))) {
            throw new com.fms.tenant.TenantLifecycleFenceException("企业用户创建资料读回与操作不一致");
        }
        return affected;
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert({
        "<script>",
        "<bind name='checkedScope' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForSql(scope)'/>",
        "INSERT INTO ${scope.userTable}",
        "(user_id, username, real_name, phone, email, role_codes, permissions_snapshot, data_scope_snapshot, enabled, deleted, created_by)",
        "VALUES (#{userId,jdbcType=BIGINT}, #{usernameBytes,jdbcType=VARBINARY}, #{realName,jdbcType=LONGVARCHAR},",
        "#{phone,jdbcType=LONGVARCHAR}, #{email,jdbcType=LONGVARCHAR}, CAST(#{roleCodesJson,jdbcType=LONGVARCHAR} AS JSON),",
        "NULL, #{dataScopeSnapshot,jdbcType=VARCHAR}, 1, 0, #{createdBy,jdbcType=BIGINT})",
        "</script>"
    })
    int insertTenantUserSql(@Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("userId") long userId, @Param("usernameBytes") byte[] usernameBytes,
        @Param("realName") String realName, @Param("phone") String phone, @Param("email") String email,
        @Param("roleCodesJson") String roleCodesJson, @Param("dataScopeSnapshot") String dataScopeSnapshot,
        @Param("createdBy") long createdBy);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForCreatedRead(scope)"/>
        SELECT member_revision FROM `${checkedScope.userTable}`
        WHERE user_id = #{userId,jdbcType=BIGINT} AND username = #{usernameBytes,jdbcType=VARBINARY}
          AND created_by = #{createdBy,jdbcType=BIGINT} AND enabled = 1 AND deleted = 0
          AND BINARY real_name &lt;=> BINARY #{realName,jdbcType=LONGVARCHAR}
          AND BINARY phone &lt;=> BINARY #{phone,jdbcType=LONGVARCHAR}
          AND BINARY email &lt;=> BINARY #{email,jdbcType=LONGVARCHAR}
          AND role_codes = CAST(#{roleCodesJson,jdbcType=LONGVARCHAR} AS JSON)
          AND BINARY data_scope_snapshot &lt;=> BINARY #{dataScopeSnapshot,jdbcType=VARCHAR}
        </script>
        """)
    Integer countCreatedUserSql(@Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("userId") long userId, @Param("usernameBytes") byte[] usernameBytes,
        @Param("realName") String realName, @Param("phone") String phone, @Param("email") String email,
        @Param("roleCodesJson") String roleCodesJson, @Param("dataScopeSnapshot") String dataScopeSnapshot,
        @Param("createdBy") long createdBy);

    default List<UserResetMemberFact> selectResetMemberFacts(
        TenantTableRouteService.UserManageScope scope, long userId) {
        if (scope == null || userId <= 0) throw new IllegalArgumentException("用户重置成员证明范围无效");
        scope.beforeSql();
        TenantTableRouteService.UserManageScope.requireForResetIdentityProofSql(scope);
        try {
            return selectResetMemberFactsSql(scope, userId);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "tenant_id", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(column = "login_username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY,
            typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class),
        @Arg(column = "deleted", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class)
    })
    @Select({
        "<script>",
        "SELECT tenant_id, user_id, login_username, enabled, deleted FROM ${scope.resetMemberTable}",
        "<bind name='checkedTarget' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireFixedTargetUserId(scope,userId)'/>",
        "WHERE user_id = #{userId,jdbcType=BIGINT} ORDER BY tenant_id, user_id FOR UPDATE",
        "</script>"
    })
    List<UserResetMemberFact> selectResetMemberFactsSql(
        @Param("scope") TenantTableRouteService.UserManageScope scope, @Param("userId") long userId);

    default List<UserResetMemberFact> selectRecoveryMemberInCurrentTenant(
        TenantTableRouteService.UserManageScope scope, long userId) {
        if (scope == null || userId <= 0) throw new IllegalArgumentException("恢复目标成员范围无效");
        scope.beforeSql();
        TenantTableRouteService.UserManageScope.requireForResetIdentityProofSql(scope);
        try { return selectRecoveryMemberInCurrentTenantSql(scope, userId); }
        finally { scope.afterSql(); }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "tenant_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "login_username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "deleted", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class)
    })
    @Select({"<script>",
        "<bind name='checkedTarget' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireFixedTargetUserId(scope,userId)'/>",
        "SELECT tenant_id,user_id,login_username,enabled,deleted FROM ${scope.resetMemberTable}",
        "WHERE tenant_id=#{scope.tenantId,jdbcType=BIGINT} AND user_id=#{userId,jdbcType=BIGINT} LIMIT 2 FOR UPDATE",
        "</script>"})
    List<UserResetMemberFact> selectRecoveryMemberInCurrentTenantSql(
        @Param("scope") TenantTableRouteService.UserManageScope scope, @Param("userId") long userId);

    default List<Long> selectResetProfileIds(TenantTableRouteService.UserManageScope scope, long userId) {
        if (scope == null || userId <= 0) throw new IllegalArgumentException("用户重置平台资料证明范围无效");
        scope.beforeSql();
        TenantTableRouteService.UserManageScope.requireForResetIdentityProofSql(scope);
        try {
            return selectResetProfileIdsSql(scope, userId);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select({
        "<script>",
        "<bind name='checkedTarget' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireFixedTargetUserId(scope,userId)'/>",
        "SELECT user_id FROM ${scope.resetProfileTable}",
        "WHERE user_id = #{userId,jdbcType=BIGINT} LIMIT 2",
        "</script>"
    })
    List<Long> selectResetProfileIdsSql(
        @Param("scope") TenantTableRouteService.UserManageScope scope, @Param("userId") long userId);

    default List<UserResetTenantFact> selectResetTenantUserForUpdate(
        TenantTableRouteService.UserManageScope scope, long userId) {
        return withSql(scope, () -> selectResetTenantUserForUpdateSql(scope, userId));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(column = "username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY,
            typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class)
    })
    @Select({
        "<script>",
        "<bind name='checkedScope' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForSql(scope)'/>",
        "SELECT user_id, username, enabled",
        "FROM ${scope.userTable} WHERE user_id = #{userId,jdbcType=BIGINT} AND deleted = 0 LIMIT 2 FOR UPDATE",
        "</script>"
    })
    List<UserResetTenantFact> selectResetTenantUserForUpdateSql(
        @Param("scope") TenantTableRouteService.UserManageScope scope, @Param("userId") long userId);

    default List<TenantAdminResetUserFact> selectTenantAdminResetUserForUpdate(
        TenantTableRouteService.UserManageScope scope, long userId) {
        if (scope == null || userId <= 0) throw new IllegalArgumentException("初始管理员固定目标无效");
        scope.beforeSql();
        try {
            return selectTenantAdminResetUserForUpdateSql(scope, userId);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(column = "username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY,
            typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "role_codes", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class),
        @Arg(column = "deleted", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class)
    })
    @Select({
        "<script>",
        "<bind name='checkedScope' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForTenantAdminResetSql(scope)'/>",
        "<bind name='checkedTarget' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireFixedTargetUserId(scope,userId)'/>",
        "SELECT user_id, username, role_codes, enabled, deleted FROM ${scope.tenantAdminResetUserTable}",
        "WHERE user_id = #{userId,jdbcType=BIGINT} LIMIT 2 FOR UPDATE",
        "</script>"
    })
    List<TenantAdminResetUserFact> selectTenantAdminResetUserForUpdateSql(
        @Param("scope") TenantTableRouteService.UserManageScope scope, @Param("userId") long userId);

    default List<TenantAdminResetRoleFact> selectTenantAdminResetCompanyAdminRoleForUpdate(
        TenantTableRouteService.UserManageScope scope) {
        if (scope == null) throw new IllegalArgumentException("初始管理员角色证明范围无效");
        scope.beforeSql();
        try {
            return selectTenantAdminResetCompanyAdminRoleForUpdateSql(scope);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "role_code", javaType = byte[].class, jdbcType = JdbcType.VARBINARY,
            typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class)
    })
    @Select({
        "<script>",
        "<bind name='checkedScope' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForTenantAdminResetSql(scope)'/>",
        "SELECT role_code, enabled FROM ${scope.tenantAdminResetRoleTable}",
        "WHERE role_code = CAST('company_admin' AS BINARY) LIMIT 2 FOR UPDATE",
        "</script>"
    })
    List<TenantAdminResetRoleFact> selectTenantAdminResetCompanyAdminRoleForUpdateSql(
        @Param("scope") TenantTableRouteService.UserManageScope scope);

    default List<UserResetCredentialState> selectResetCredentialState(
        TenantTableRouteService.UserManageScope scope, long userId) {
        if (scope == null || userId <= 0) throw new IllegalArgumentException("用户认证重置范围无效");
        scope.beforeSql();
        try {
            return selectResetCredentialStateSql(scope, userId);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(column = "force_change_password", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class),
        @Arg(column = "login_fail_count", javaType = Integer.class, jdbcType = JdbcType.INTEGER,
            typeHandler = IntegerTypeHandler.class),
        @Arg(column = "locked_until_iso", javaType = String.class, jdbcType = JdbcType.VARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(column = "password_changed_at_iso", javaType = String.class, jdbcType = JdbcType.VARCHAR,
            typeHandler = StringTypeHandler.class)
    })
    @Select({
        "<script>",
        "<bind name='checkedScope' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForCredentialResetSql(scope)'/>",
        "<bind name='checkedTarget' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireFixedTargetUserId(scope,userId)'/>",
        "SELECT user_id, force_change_password, login_fail_count, locked_until_iso, password_changed_at_iso",
        "FROM platform_identity_user WHERE user_id = #{userId,jdbcType=BIGINT} LIMIT 2 FOR UPDATE",
        "</script>"
    })
    List<UserResetCredentialState> selectResetCredentialStateSql(
        @Param("scope") TenantTableRouteService.UserManageScope scope, @Param("userId") long userId);

    default List<TenantAdminResetHomeFact> selectTenantAdminResetHome(
        TenantTableRouteService.UserManageScope scope, long userId) {
        if (scope == null || userId <= 0) throw new IllegalArgumentException("初始管理员默认企业查询范围无效");
        scope.beforeSql();
        try {
            return selectTenantAdminResetHomeSql(scope, userId);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(column = "default_tenant_code", javaType = String.class, jdbcType = JdbcType.VARCHAR,
            typeHandler = StringTypeHandler.class)
    })
    @Select({
        "<script>",
        "<bind name='checkedScope' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForCredentialResetSql(scope)'/>",
        "<bind name='checkedTarget' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireFixedTargetUserId(scope,userId)'/>",
        "SELECT user_id, default_tenant_code FROM platform_identity_user",
        "WHERE user_id = #{userId,jdbcType=BIGINT} LIMIT 2 FOR UPDATE",
        "</script>"
    })
    List<TenantAdminResetHomeFact> selectTenantAdminResetHomeSql(
        @Param("scope") TenantTableRouteService.UserManageScope scope, @Param("userId") long userId);

    default int resetCredential(TenantTableRouteService.UserManageScope scope, CredentialResetRow row,
        Integer expectedForceChangePassword, Integer expectedLoginFailCount, String expectedLockedUntilIso,
        String expectedPasswordChangedAtIso) {
        if (scope == null || row == null || expectedForceChangePassword == null || expectedLoginFailCount == null) {
            throw new IllegalArgumentException("用户认证重置写入事实无效");
        }
        scope.beforeSql();
        try {
            return resetCredentialSql(scope, row, expectedForceChangePassword, expectedLoginFailCount,
                expectedLockedUntilIso, expectedPasswordChangedAtIso);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update({
        "<script>",
        "<bind name='checkedScope' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForCredentialResetSql(scope)'/>",
        "<bind name='checkedTarget' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireFixedTargetUserId(scope,row.userId)'/>",
        "UPDATE platform_identity_user SET password_hash = #{row.encodedPassword,jdbcType=LONGVARCHAR},",
        "force_change_password = 1, password_changed_at_iso = #{row.passwordChangedAtIso,jdbcType=VARCHAR},",
        "login_lock_revision = login_lock_revision + CASE",
        "WHEN login_fail_count != 0 OR locked_until_iso IS NOT NULL THEN 1 ELSE 0 END,",
        "login_fail_count = 0, locked_until_iso = NULL, update_time = CURRENT_TIMESTAMP",
        "WHERE user_id = #{row.userId,jdbcType=BIGINT}",
        "AND login_lock_revision &gt; 0",
        "AND force_change_password = #{expectedForceChangePassword,jdbcType=TINYINT}",
        "AND login_fail_count = #{expectedLoginFailCount,jdbcType=INTEGER}",
        "AND locked_until_iso &lt;=&gt; #{expectedLockedUntilIso,jdbcType=VARCHAR}",
        "AND password_changed_at_iso &lt;=&gt; #{expectedPasswordChangedAtIso,jdbcType=VARCHAR}",
        "</script>"
    })
    int resetCredentialSql(@Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("row") CredentialResetRow row,
        @Param("expectedForceChangePassword") Integer expectedForceChangePassword,
        @Param("expectedLoginFailCount") Integer expectedLoginFailCount,
        @Param("expectedLockedUntilIso") String expectedLockedUntilIso,
        @Param("expectedPasswordChangedAtIso") String expectedPasswordChangedAtIso);

    default List<EditAuditIdentityState> selectEditAuditIdentityState(
        TenantTableRouteService.UserManageScope scope, long tenantId, long userId) {
        if (scope == null) throw new IllegalArgumentException("用户编辑审计范围不能为空");
        scope.beforeSql();
        TenantTableRouteService.UserManageScope.requireForEditAuditStateSql(scope);
        try {
            return selectEditAuditIdentityStateSql(scope, tenantId, userId);
        } finally {
            scope.afterSql();
        }
    }

    private static <T> T withSql(TenantTableRouteService.UserManageScope scope, Supplier<T> operation) {
        if (scope == null) throw new IllegalArgumentException("用户管理读取范围不能为空");
        scope.beforeSql();
        try {
            return operation.get();
        } finally {
            scope.afterSql();
        }
    }

    String MEMBER_VIEW_BIND = """
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForMemberViewSql(scope)"/>
        """;

    String MEMBER_VIEW_TARGET = """
          AND (#{checkedScope.dataScope,jdbcType=VARCHAR} = 'ALL'
               OR (#{checkedScope.dataScope,jdbcType=VARCHAR} = 'SELF'
                   AND user_id = #{checkedScope.userId,jdbcType=BIGINT}))
          <if test="userId != null">AND user_id = #{userId,jdbcType=BIGINT}</if>
        """;

    // 双向对账先于筛选，避免把未被连接选中的异常成员算作零。
    String CONSISTENT_MEMBER_COUNT_SQL = """
        SELECT CASE WHEN
            EXISTS (SELECT 1 FROM member_rows m WHERE m.user_id IS NULL OR m.user_id &lt;= 0
                OR m.login_username IS NULL OR LENGTH(m.login_username) NOT BETWEEN 1 AND 256
                OR m.enabled IS NULL OR m.enabled NOT IN (0,1) OR m.deleted IS NULL OR m.deleted NOT IN (0,1))
            OR EXISTS (SELECT 1 FROM user_rows u WHERE u.user_id IS NULL OR u.user_id &lt;= 0
                OR u.username IS NULL OR LENGTH(u.username) NOT BETWEEN 1 AND 256
                OR u.enabled IS NULL OR u.enabled NOT IN (0,1) OR u.deleted IS NULL OR u.deleted NOT IN (0,1))
            OR EXISTS (SELECT 1 FROM member_rows GROUP BY user_id HAVING COUNT(*) &lt;&gt; 1)
            OR EXISTS (SELECT 1 FROM user_rows GROUP BY user_id HAVING COUNT(*) &lt;&gt; 1)
            OR EXISTS (SELECT 1 FROM member_rows WHERE deleted = 0 GROUP BY login_username HAVING COUNT(*) &gt; 1)
            OR EXISTS (SELECT 1 FROM user_rows WHERE deleted = 0 GROUP BY username HAVING COUNT(*) &gt; 1)
            OR EXISTS (SELECT 1 FROM member_rows m LEFT JOIN user_rows u ON u.user_id = m.user_id
                WHERE u.user_id IS NULL OR m.login_username &lt;&gt; u.username
                    OR m.enabled &lt;&gt; u.enabled OR m.deleted &lt;&gt; u.deleted)
            OR EXISTS (SELECT 1 FROM user_rows u LEFT JOIN member_rows m ON m.user_id = u.user_id
                WHERE m.user_id IS NULL)
            OR EXISTS (SELECT 1 FROM member_rows m WHERE
                (SELECT COUNT(*) FROM `${identityTable}` p WHERE p.user_id = m.user_id) &lt;&gt; 1)
            THEN NULL ELSE (SELECT COUNT(*) FROM member_rows WHERE deleted = 0) END
        </script>
        """;

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(MEMBER_VIEW_BIND + """
        <bind name="identityTable" value="checkedScope.memberViewIdentityTable"/>
        WITH member_rows AS (
            SELECT user_id, login_username, enabled, deleted
            FROM `${checkedScope.memberViewMembershipTable}` WHERE tenant_id = #{checkedScope.tenantId,jdbcType=BIGINT}
        """ + MEMBER_VIEW_TARGET + """
        ), user_rows AS (
            SELECT user_id, username, enabled, deleted
            FROM `${checkedScope.memberViewUserTable}` WHERE 1 = 1
        """ + MEMBER_VIEW_TARGET + """
        )
        """ + CONSISTENT_MEMBER_COUNT_SQL)
    Long countConsistentMembersSql(@Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("userId") Long userId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForCreateOccupancySql(scope)"/>
        <bind name="identityTable" value="checkedScope.createOccupancyIdentityTable"/>
        WITH member_rows AS (
            SELECT user_id, login_username, enabled, deleted
            FROM `${checkedScope.createOccupancyMemberTable}` WHERE tenant_id = #{checkedScope.tenantId,jdbcType=BIGINT}
        ), user_rows AS (
            SELECT user_id, username, enabled, deleted
            FROM `${checkedScope.createOccupancyUserTable}`
        )
        """ + CONSISTENT_MEMBER_COUNT_SQL)
    Long countCreateOccupancySql(@Param("scope") TenantTableRouteService.UserManageScope scope);

    String MEMBER_VIEW_COLUMNS = """
        SELECT u.user_id, u.username, u.real_name,
               CASE WHEN u.phone IS NULL THEN NULL
                    WHEN CHAR_LENGTH(u.phone) = 0 THEN ''
                    WHEN CHAR_LENGTH(u.phone) = 11 AND u.phone REGEXP '^[0-9]{11}$'
                        THEN CONCAT(LEFT(u.phone, 3), '****', RIGHT(u.phone, 4))
                    ELSE '****' END AS phone,
               u.role_codes, u.enabled, u.create_time, u.member_revision
        """;

    String MEMBER_VIEW_FROM = """
        FROM `${checkedScope.memberViewUserTable}` u
        INNER JOIN `${checkedScope.memberViewMembershipTable}` m ON m.user_id = u.user_id
            AND m.tenant_id = #{checkedScope.tenantId,jdbcType=BIGINT}
            AND m.login_username = u.username AND m.enabled = u.enabled AND m.deleted = 0
        WHERE u.deleted = 0 AND u.enabled IN (0,1)
          AND (#{checkedScope.dataScope,jdbcType=VARCHAR} = 'ALL'
               OR (#{checkedScope.dataScope,jdbcType=VARCHAR} = 'SELF'
                   AND u.user_id = #{checkedScope.userId,jdbcType=BIGINT}))
        """;

    String MEMBER_VIEW_FILTERS = """
        <if test="keyword != null and !keyword.isEmpty()">
            AND (LOCATE(BINARY LOWER(CONVERT(#{keyword,jdbcType=VARCHAR} USING utf8mb4)),
                        BINARY LOWER(CONVERT(u.username USING utf8mb4))) &gt; 0
                 OR LOCATE(BINARY LOWER(CONVERT(#{keyword,jdbcType=VARCHAR} USING utf8mb4)),
                        BINARY LOWER(u.real_name)) &gt; 0)
        </if>
        <if test="roleCode != null and !roleCode.isEmpty()">
            AND JSON_CONTAINS(u.role_codes, JSON_QUOTE(#{roleCode,jdbcType=VARCHAR})) = 1
        </if>
        <if test="enabled != null">AND u.enabled = #{enabled,jdbcType=TINYINT}</if>
        """;

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "real_name", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "phone", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "role_codes", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "create_time", javaType = LocalDateTime.class, jdbcType = JdbcType.TIMESTAMP),
        @Arg(column = "member_revision", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class)
    })
    @Results(id = "memberViewFacts")
    @Select(MEMBER_VIEW_BIND + MEMBER_VIEW_COLUMNS + MEMBER_VIEW_FROM + MEMBER_VIEW_FILTERS + """
        ORDER BY u.create_time DESC, u.user_id DESC
        LIMIT #{limit,jdbcType=INTEGER} OFFSET #{offset,jdbcType=BIGINT}
        </script>
        """)
    List<TenantMemberViewRow> selectMemberPageSql(@Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("keyword") String keyword, @Param("roleCode") String roleCode, @Param("enabled") Boolean enabled,
        @Param("offset") long offset, @Param("limit") int limit);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(MEMBER_VIEW_BIND + "SELECT COUNT(*)\n" + MEMBER_VIEW_FROM + MEMBER_VIEW_FILTERS + "</script>")
    long countMemberPageSql(@Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("keyword") String keyword, @Param("roleCode") String roleCode, @Param("enabled") Boolean enabled);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("memberViewFacts")
    @Select(MEMBER_VIEW_BIND + MEMBER_VIEW_COLUMNS + MEMBER_VIEW_FROM + """
          AND u.user_id = #{userId,jdbcType=BIGINT}
        </script>
        """)
    TenantMemberViewRow selectMemberDetailSql(@Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("userId") long userId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(column = "username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY,
            typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "real_name", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(column = "phone", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(column = "email", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(column = "role_codes", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(column = "data_scope_snapshot", javaType = String.class, jdbcType = JdbcType.VARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class),
        @Arg(column = "deleted", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class),
        @Arg(column = "member_revision", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class)
    })
    @Results(id = "visibleUserManagementFacts")
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForSql(scope)"/>
        SELECT user_id, username, real_name, phone, email, role_codes, data_scope_snapshot, enabled, deleted,
               NULL AS member_revision
        FROM `${checkedScope.userTable}`
        WHERE deleted = 0
          AND (#{checkedScope.dataScope,jdbcType=VARCHAR} = 'ALL'
            OR user_id = #{checkedScope.userId,jdbcType=BIGINT})
        ORDER BY user_id
        </script>
        """)
    List<TenantUserManagementRow> selectVisibleUsersSql(
        @Param("scope") TenantTableRouteService.UserManageScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT),
        @Arg(column = "username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY),
        @Arg(column = "real_name", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR),
        @Arg(column = "phone", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR),
        @Arg(column = "role_codes", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT),
        @Arg(column = "create_time", javaType = LocalDateTime.class, jdbcType = JdbcType.TIMESTAMP)
    })
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForExportSql(scope)"/>
        SELECT tenant_user.user_id, tenant_user.username, tenant_user.real_name,
            CASE WHEN NOT (#{phoneAll,jdbcType=BOOLEAN} OR (#{phoneSelf,jdbcType=BOOLEAN}
                          AND tenant_user.user_id=#{checkedScope.userId,jdbcType=BIGINT})) THEN NULL
                 WHEN tenant_user.phone IS NULL THEN NULL
                 WHEN CHAR_LENGTH(tenant_user.phone) = 0 THEN ''
                 WHEN CHAR_LENGTH(tenant_user.phone) = 11 AND tenant_user.phone REGEXP '^[0-9]{11}$'
                     THEN CONCAT(LEFT(tenant_user.phone, 3), '****', RIGHT(tenant_user.phone, 4))
                 ELSE '****' END AS phone,
            tenant_user.role_codes, tenant_user.enabled, tenant_user.create_time
        FROM `${checkedScope.exportUserTable}` tenant_user
        INNER JOIN `${checkedScope.exportMemberTable}` membership
            ON membership.tenant_id = #{checkedScope.tenantId,jdbcType=BIGINT}
            AND membership.user_id = tenant_user.user_id
            AND membership.deleted = 0 AND membership.enabled = tenant_user.enabled
        WHERE tenant_user.deleted = 0 AND tenant_user.enabled IN (0, 1)
          AND (#{checkedScope.dataScope,jdbcType=VARCHAR} = 'ALL'
            OR (#{checkedScope.dataScope,jdbcType=VARCHAR} = 'SELF'
              AND tenant_user.user_id = #{checkedScope.userId,jdbcType=BIGINT}))
        <choose>
            <when test="selectedIds != null and !selectedIds.isEmpty()">
                AND tenant_user.user_id IN
                <foreach collection="selectedIds" item="userId" open="(" separator="," close=")">
                    #{userId,jdbcType=BIGINT}
                </foreach>
            </when>
            <otherwise>
                <if test="keyword != null and !keyword.isEmpty()">
                    AND (LOCATE(BINARY LOWER(CONVERT(#{keyword,jdbcType=VARCHAR} USING utf8mb4)),
                            BINARY LOWER(CONVERT(tenant_user.username USING utf8mb4))) &gt; 0
                         OR LOCATE(BINARY LOWER(CONVERT(#{keyword,jdbcType=VARCHAR} USING utf8mb4)),
                            BINARY LOWER(tenant_user.real_name)) &gt; 0)
                </if>
                <if test="roleCode != null and !roleCode.isEmpty()">
                    AND JSON_CONTAINS(tenant_user.role_codes, JSON_QUOTE(#{roleCode,jdbcType=VARCHAR})) = 1
                </if>
                <if test="enabled != null">
                    AND tenant_user.enabled = #{enabled,jdbcType=TINYINT}
                </if>
            </otherwise>
        </choose>
        ORDER BY tenant_user.create_time DESC, tenant_user.user_id DESC
        LIMIT #{limit,jdbcType=INTEGER}
        </script>
        """)
    List<UserExportRow> selectExportRowsSql(@Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("keyword") String keyword, @Param("roleCode") String roleCode, @Param("enabled") Boolean enabled,
        @Param("selectedIds") List<Long> selectedIds, @Param("limit") int limit,
        @Param("phoneAll") boolean phoneAll, @Param("phoneSelf") boolean phoneSelf);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("visibleUserManagementFacts")
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForSql(scope)"/>
        SELECT user_id, username, real_name, phone, email, role_codes, data_scope_snapshot, enabled, deleted,
               member_revision
        FROM `${checkedScope.userTable}`
        WHERE user_id = #{userId,jdbcType=BIGINT} AND deleted = 0
          AND (#{checkedScope.dataScope,jdbcType=VARCHAR} = 'ALL'
            OR user_id = #{checkedScope.userId,jdbcType=BIGINT})
        <if test="lockForEdit">FOR UPDATE</if>
        </script>
        """)
    TenantUserManagementRow selectVisibleUserSql(@Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("userId") long userId, @Param("lockForEdit") boolean lockForEdit);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForDeletedRead(scope)"/>
        SELECT member_revision FROM `${checkedScope.userTable}`
        WHERE user_id = #{userId,jdbcType=BIGINT} AND enabled = #{enabled,jdbcType=TINYINT} AND deleted = 1
          AND (#{checkedScope.dataScope,jdbcType=VARCHAR} = 'ALL'
            OR user_id = #{checkedScope.userId,jdbcType=BIGINT})
        </script>
        """)
    Long selectDeletedUserRevisionSql(@Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("userId") long userId, @Param("enabled") int enabled);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(column = "force_change_password", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class)
    })
    @Select({
        "<script>",
        "SELECT identity_user.user_id, identity_user.force_change_password",
        "FROM ${scope.editAuditPlatformIdentityUserTable} identity_user",
        "INNER JOIN ${scope.editAuditMemberTable} member",
        "ON member.user_id = identity_user.user_id",
        "WHERE identity_user.user_id = #{userId,jdbcType=BIGINT}",
        "AND member.tenant_id = #{tenantId,jdbcType=BIGINT} AND member.deleted = 0",
        "LIMIT 2",
        "</script>"
    })
    List<EditAuditIdentityState> selectEditAuditIdentityStateSql(
        @Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("tenantId") long tenantId, @Param("userId") long userId);

    default List<RoleCodeFact> selectRoleCodeFacts(TenantTableRouteService.UserManageScope scope) {
        if (scope == null) throw new IllegalArgumentException("用户角色校验范围不能为空");
        scope.beforeSql();
        TenantTableRouteService.UserManageScope.requireForRoleBindingSql(scope);
        try {
            return selectRoleCodeFactsSql(scope);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "role_code", javaType = byte[].class, jdbcType = JdbcType.VARBINARY,
            typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "data_scope", javaType = String.class, jdbcType = JdbcType.VARCHAR,
            typeHandler = StringTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class),
        @Arg(column = "revision", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(column = "permissions", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR,
            typeHandler = StringTypeHandler.class)
    })
    @Select({
        "<script>",
        "SELECT role_code, data_scope, enabled, revision, permissions FROM ${scope.roleBindingTable} ORDER BY id FOR SHARE",
        "</script>"
    })
    List<RoleCodeFact> selectRoleCodeFactsSql(@Param("scope") TenantTableRouteService.UserManageScope scope);

    default int updateUser(TenantTableRouteService.UserManageScope scope, long userId, String realName,
        String phone, String email, String roleCodesJson, String dataScopeSnapshot) {
        if (scope == null) throw new IllegalArgumentException("用户更新范围不能为空");
        scope.beforeSql();
        TenantTableRouteService.UserManageScope.requireForSql(scope);
        try {
            return updateUserSql(scope, userId, realName, phone, email, roleCodesJson, dataScopeSnapshot);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update({
        "<script>",
        "UPDATE ${scope.userTable}",
        "SET real_name = #{realName,jdbcType=LONGVARCHAR}, phone = #{phone,jdbcType=LONGVARCHAR},",
        "email = #{email,jdbcType=LONGVARCHAR}, role_codes = CAST(#{roleCodesJson,jdbcType=LONGVARCHAR} AS JSON),",
        "data_scope_snapshot = #{dataScopeSnapshot,jdbcType=VARCHAR},",
        "member_revision = member_revision + 1, update_time = CURRENT_TIMESTAMP",
        "WHERE user_id = #{userId,jdbcType=BIGINT} AND deleted = 0",
        "</script>"
    })
    int updateUserSql(@Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("userId") long userId, @Param("realName") String realName,
        @Param("phone") String phone, @Param("email") String email,
        @Param("roleCodesJson") String roleCodesJson, @Param("dataScopeSnapshot") String dataScopeSnapshot);

    default int updateUserEnabled(TenantTableRouteService.UserManageScope scope, long userId, int expectedEnabled, int enabled) {
        if (enabled != 0 && enabled != 1) throw new IllegalArgumentException("用户状态必须为0或1");
        return withSql(scope, () -> updateUserEnabledSql(scope, userId, expectedEnabled, enabled));
    }

    default int updateMemberEnabled(TenantTableRouteService.UserManageScope scope, long tenantId,
        long userId, int expectedEnabled, int enabled) {
        if (enabled != 0 && enabled != 1) throw new IllegalArgumentException("成员状态必须为0或1");
        return withIdentitySql(scope, () -> updateMemberEnabledSql(scope, tenantId, userId, expectedEnabled, enabled));
    }

    default int softDeleteUser(TenantTableRouteService.UserManageScope scope, long userId) {
        return withSql(scope, () -> softDeleteUserSql(scope, userId));
    }

    default int softDeleteMember(TenantTableRouteService.UserManageScope scope, long tenantId, long userId) {
        return withIdentitySql(scope, () -> softDeleteMemberSql(scope, tenantId, userId));
    }

    private static <T> T withIdentitySql(TenantTableRouteService.UserManageScope scope, Supplier<T> operation) {
        if (scope == null) throw new IllegalArgumentException("用户管理范围不能为空");
        scope.beforeSql();
        try {
            return operation.get();
        } finally {
            scope.afterSql();
        }
    }

    @Update({
        "<script>",
        "<bind name='checkedScope' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForSql(scope)'/>",
        "UPDATE ${scope.userTable} SET enabled = #{enabled,jdbcType=TINYINT},",
        "member_revision = member_revision + 1, update_time = CURRENT_TIMESTAMP",
        "WHERE user_id = #{userId,jdbcType=BIGINT} AND enabled = #{expectedEnabled,jdbcType=TINYINT} AND deleted = 0",
        "</script>"
    })
    int updateUserEnabledSql(@Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("userId") long userId, @Param("expectedEnabled") int expectedEnabled,
        @Param("enabled") int enabled);

    @Update({
        "<script>",
        "<bind name='checkedScope' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForIdentitySql(scope)'/>",
        "UPDATE ${scope.memberTable} SET enabled = #{enabled,jdbcType=TINYINT}, update_time = CURRENT_TIMESTAMP",
        "WHERE tenant_id = #{tenantId,jdbcType=BIGINT} AND user_id = #{userId,jdbcType=BIGINT} AND enabled = #{expectedEnabled,jdbcType=TINYINT} AND deleted = 0",
        "</script>"
    })
    int updateMemberEnabledSql(@Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("tenantId") long tenantId, @Param("userId") long userId,
        @Param("expectedEnabled") int expectedEnabled, @Param("enabled") int enabled);

    @Update({
        "<script>",
        "<bind name='checkedScope' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForSql(scope)'/>",
        "UPDATE ${scope.userTable} SET deleted = 1, member_revision = member_revision + 1, update_time = CURRENT_TIMESTAMP",
        "WHERE user_id = #{userId,jdbcType=BIGINT} AND deleted = 0",
        "</script>"
    })
    int softDeleteUserSql(@Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("userId") long userId);

    @Update({
        "<script>",
        "<bind name='checkedScope' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForIdentitySql(scope)'/>",
        "UPDATE ${scope.memberTable} SET deleted = 1, update_time = CURRENT_TIMESTAMP",
        "WHERE tenant_id = #{tenantId,jdbcType=BIGINT} AND user_id = #{userId,jdbcType=BIGINT} AND deleted = 0",
        "</script>"
    })
    int softDeleteMemberSql(@Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("tenantId") long tenantId, @Param("userId") long userId);
    default List<IdentityTenantMembershipRow> selectMemberIdentityState(
        TenantTableRouteService.UserManageScope scope, long tenantId, long userId) {
        return withIdentitySql(scope, () -> selectMemberIdentityStateSql(scope, tenantId, userId));
    }

    @Select({
        "<script>",
        "<bind name='checkedScope' value='@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForIdentitySql(scope)'/>",
        "SELECT tenant_id, enabled, deleted FROM ${scope.memberTable}",
        "WHERE tenant_id = #{tenantId,jdbcType=BIGINT} AND user_id = #{userId,jdbcType=BIGINT}",
        "LIMIT 2 FOR UPDATE",
        "</script>"
    })
    @ConstructorArgs({
        @Arg(column = "tenant_id", javaType = Long.class, id = true),
        @Arg(column = "enabled", javaType = Integer.class),
        @Arg(column = "deleted", javaType = Integer.class)
    })
    List<IdentityTenantMembershipRow> selectMemberIdentityStateSql(
        @Param("scope") TenantTableRouteService.UserManageScope scope,
        @Param("tenantId") long tenantId, @Param("userId") long userId);}
