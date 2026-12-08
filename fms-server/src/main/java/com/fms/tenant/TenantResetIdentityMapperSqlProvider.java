package com.fms.tenant;

import java.util.List;
import java.util.Map;

/** RESET身份证明和目标成员清理只使用Route签发的固定能力。 */
public final class TenantResetIdentityMapperSqlProvider {
    private TenantResetIdentityMapperSqlProvider() { }

    public static String selectPlatformIdentity(Map<String, Object> parameters) {
        TenantTableRouteService.TenantResetAdministratorProofScope scope = proofScope(parameters, "platform_identity_user");
        return select(scope.getColumns("platform_identity_user"), List.of("user_id"),
            scope.getTable("platform_identity_user"),
            "WHERE user_id=#{scope.initialAdministratorUserId,jdbcType=BIGINT} LIMIT 2");
    }

    public static String selectTenantMember(Map<String, Object> parameters) {
        TenantTableRouteService.TenantResetAdministratorProofScope scope = proofScope(parameters, "identity_tenant_member");
        return select(scope.getColumns("identity_tenant_member"),
            List.of("tenant_id", "user_id", "login_username", "enabled", "deleted"),
            scope.getTable("identity_tenant_member"),
            "WHERE tenant_id=#{scope.tenantId,jdbcType=BIGINT} "
                + "AND user_id=#{scope.initialAdministratorUserId,jdbcType=BIGINT} LIMIT 2");
    }

    public static String selectEnterpriseUser(Map<String, Object> parameters) {
        TenantTableRouteService.TenantResetAdministratorProofScope scope = proofScope(parameters, "user");
        return select(scope.getColumns("user"),
            List.of("user_id", "username", "role_codes", "enabled", "deleted"),
            scope.getTable("user"),
            "WHERE user_id=#{scope.initialAdministratorUserId,jdbcType=BIGINT} LIMIT 2");
    }

    public static String selectCompanyAdminRole(Map<String, Object> parameters) {
        TenantTableRouteService.TenantResetAdministratorProofScope scope = proofScope(parameters, "role");
        return select(scope.getColumns("role"), List.of("role_code", "enabled"), scope.getTable("role"),
            "WHERE role_code=#{roleCode,jdbcType=VARBINARY} LIMIT 2");
    }

    public static String deleteOtherEnterpriseUsers(Map<String, Object> parameters) {
        TenantTableRouteService.TenantResetIdentityCleanupScope scope = cleanupScope(parameters, "user");
        return "DELETE FROM `" + scope.getTable("user")
            + "` WHERE user_id <> #{scope.initialAdministratorUserId,jdbcType=BIGINT}";
    }

    public static String deleteOtherTenantMembers(Map<String, Object> parameters) {
        TenantTableRouteService.TenantResetIdentityCleanupScope scope = cleanupScope(parameters, "identity_tenant_member");
        return "DELETE FROM `" + scope.getTable("identity_tenant_member")
            + "` WHERE tenant_id=#{scope.tenantId,jdbcType=BIGINT} "
            + "AND user_id <> #{scope.initialAdministratorUserId,jdbcType=BIGINT}";
    }

    public static String deleteAllTenantMembers(Map<String, Object> parameters) {
        TenantTableRouteService.TenantIdentityMemberDeleteScope scope = deleteScope(parameters, "identity_tenant_member");
        return "DELETE FROM `" + scope.getTable("identity_tenant_member")
            + "` WHERE tenant_id=#{scope.tenantId,jdbcType=BIGINT}";
    }

    private static String select(List<String> columns, List<String> expectedColumns, String table, String predicate) {
        if (table == null || !columns.equals(expectedColumns)) {
            throw new TenantLifecycleFenceException("RESET身份证明列或表无效");
        }
        return "SELECT " + String.join(",", columns) + " FROM `" + table + "` " + predicate;
    }

    private static TenantTableRouteService.TenantResetAdministratorProofScope proofScope(
        Map<String, Object> parameters, String logicalTable) {
        Object value = parameters.get("scope");
        if (!(value instanceof TenantTableRouteService.TenantResetAdministratorProofScope scope)) {
            throw new TenantLifecycleFenceException("RESET管理员证明Scope缺失");
        }
        return TenantTableRouteService.TenantResetAdministratorProofScope.requireForSql(scope, logicalTable);
    }

    private static TenantTableRouteService.TenantResetIdentityCleanupScope cleanupScope(
        Map<String, Object> parameters, String logicalTable) {
        Object value = parameters.get("scope");
        if (!(value instanceof TenantTableRouteService.TenantResetIdentityCleanupScope scope)) {
            throw new TenantLifecycleFenceException("RESET身份清理Scope缺失");
        }
        return TenantTableRouteService.TenantResetIdentityCleanupScope.requireForSql(scope, logicalTable);
    }

    private static TenantTableRouteService.TenantIdentityMemberDeleteScope deleteScope(
        Map<String, Object> parameters, String logicalTable) {
        Object value = parameters.get("scope");
        if (!(value instanceof TenantTableRouteService.TenantIdentityMemberDeleteScope scope)) {
            throw new TenantLifecycleFenceException("企业成员删除Scope缺失");
        }
        return TenantTableRouteService.TenantIdentityMemberDeleteScope.requireForSql(scope, logicalTable);
    }
}
