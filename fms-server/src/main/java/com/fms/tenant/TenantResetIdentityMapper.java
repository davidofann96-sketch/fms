package com.fms.tenant;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.DeleteProvider;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.SelectProvider;
import org.apache.ibatis.type.ByteArrayTypeHandler;
import org.apache.ibatis.type.IntegerTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LongTypeHandler;

/** RESET保留初始管理员与清理公共成员边的固定身份SQL。 */
@Mapper
interface TenantResetIdentityMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @SelectProvider(type = TenantResetIdentityMapperSqlProvider.class, method = "selectPlatformIdentity")
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class)
    })
    List<PlatformIdentityIdRow> selectPlatformIdentity(
        @Param("scope") TenantTableRouteService.TenantResetAdministratorProofScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @SelectProvider(type = TenantResetIdentityMapperSqlProvider.class, method = "selectTenantMember")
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
    List<TenantMemberProofRow> selectTenantMember(
        @Param("scope") TenantTableRouteService.TenantResetAdministratorProofScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @SelectProvider(type = TenantResetIdentityMapperSqlProvider.class, method = "selectEnterpriseUser")
    @ConstructorArgs({
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT,
            typeHandler = LongTypeHandler.class),
        @Arg(column = "username", javaType = byte[].class, jdbcType = JdbcType.VARBINARY,
            typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "role_codes", javaType = String.class, jdbcType = JdbcType.VARCHAR),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class),
        @Arg(column = "deleted", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class)
    })
    List<EnterpriseUserProofRow> selectEnterpriseUser(
        @Param("scope") TenantTableRouteService.TenantResetAdministratorProofScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @SelectProvider(type = TenantResetIdentityMapperSqlProvider.class, method = "selectCompanyAdminRole")
    @ConstructorArgs({
        @Arg(column = "role_code", javaType = byte[].class, jdbcType = JdbcType.VARBINARY,
            typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT,
            typeHandler = IntegerTypeHandler.class)
    })
    List<CompanyAdminRoleProofRow> selectCompanyAdminRole(
        @Param("scope") TenantTableRouteService.TenantResetAdministratorProofScope scope,
        @Param("roleCode") byte[] roleCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @DeleteProvider(type = TenantResetIdentityMapperSqlProvider.class, method = "deleteOtherEnterpriseUsers")
    int deleteOtherEnterpriseUsers(
        @Param("scope") TenantTableRouteService.TenantResetIdentityCleanupScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @DeleteProvider(type = TenantResetIdentityMapperSqlProvider.class, method = "deleteOtherTenantMembers")
    int deleteOtherTenantMembers(
        @Param("scope") TenantTableRouteService.TenantResetIdentityCleanupScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @DeleteProvider(type = TenantResetIdentityMapperSqlProvider.class, method = "deleteAllTenantMembers")
    int deleteAllTenantMembers(
        @Param("scope") TenantTableRouteService.TenantIdentityMemberDeleteScope scope);

    static List<PlatformIdentityIdRow> readPlatformIdentity(TenantResetIdentityMapper mapper,
        TenantTableRouteService.TenantResetAdministratorProofScope scope) {
        return withSql("platform_identity_user", scope::checkCurrentAction, scope::beforeSql,
            scope::afterSql, () -> mapper.selectPlatformIdentity(scope));
    }

    static List<TenantMemberProofRow> readTenantMember(TenantResetIdentityMapper mapper,
        TenantTableRouteService.TenantResetAdministratorProofScope scope) {
        return withSql("identity_tenant_member", scope::checkCurrentAction, scope::beforeSql,
            scope::afterSql, () -> mapper.selectTenantMember(scope));
    }

    static List<EnterpriseUserProofRow> readEnterpriseUser(TenantResetIdentityMapper mapper,
        TenantTableRouteService.TenantResetAdministratorProofScope scope) {
        return withSql("user", scope::checkCurrentAction, scope::beforeSql,
            scope::afterSql, () -> mapper.selectEnterpriseUser(scope));
    }

    static List<CompanyAdminRoleProofRow> readCompanyAdminRole(TenantResetIdentityMapper mapper,
        TenantTableRouteService.TenantResetAdministratorProofScope scope, byte[] roleCode) {
        return withSql("role", scope::checkCurrentAction, scope::beforeSql,
            scope::afterSql, () -> mapper.selectCompanyAdminRole(scope, roleCode));
    }

    static int deleteOtherEnterpriseUsers(TenantResetIdentityMapper mapper,
        TenantTableRouteService.TenantResetIdentityCleanupScope scope) {
        return withSql("user", scope::checkCurrentAction, scope::beforeSql,
            scope::afterSql, () -> mapper.deleteOtherEnterpriseUsers(scope));
    }

    static int deleteOtherTenantMembers(TenantResetIdentityMapper mapper,
        TenantTableRouteService.TenantResetIdentityCleanupScope scope) {
        return withSql("identity_tenant_member", scope::checkCurrentAction, scope::beforeSql,
            scope::afterSql, () -> mapper.deleteOtherTenantMembers(scope));
    }

    static int deleteAllTenantMembers(TenantResetIdentityMapper mapper,
        TenantTableRouteService.TenantIdentityMemberDeleteScope scope) {
        return withSql("identity_tenant_member", scope::checkCurrentAction, scope::beforeSql,
            scope::afterSql, () -> mapper.deleteAllTenantMembers(scope));
    }

    private static <T> T withSql(String logicalTable, Runnable check, Consumer<String> beforeSql,
        Runnable afterSql, Supplier<T> sql) {
        check.run();
        beforeSql.accept(logicalTable);
        Throwable failure = null;
        try {
            return sql.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            try {
                afterSql.run();
                check.run();
            } catch (RuntimeException | Error cleanupFailure) {
                if (failure != null) {
                    if (failure != cleanupFailure) failure.addSuppressed(cleanupFailure);
                } else {
                    throw cleanupFailure;
                }
            }
        }
    }

    record PlatformIdentityIdRow(Long userId) { }
    record TenantMemberProofRow(Long tenantId, Long userId, byte[] loginUsername, Integer enabled, Integer deleted) { }
    record EnterpriseUserProofRow(Long userId, byte[] username, String roleCodesJson,
        Integer enabled, Integer deleted) { }
    record CompanyAdminRoleProofRow(byte[] roleCode, Integer enabled) { }
}
