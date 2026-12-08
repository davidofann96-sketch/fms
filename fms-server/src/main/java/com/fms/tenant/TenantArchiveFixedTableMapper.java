package com.fms.tenant;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.DeleteProvider;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.SelectProvider;
import org.apache.ibatis.type.ByteArrayTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LongTypeHandler;

/** 固定目录企业表组的归档、财务事实读取与受限整表删除。 */
@Mapper
interface TenantArchiveFixedTableMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "employee_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(column = "wx_user_id", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(column = "user_id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class)
    })
    @SelectProvider(type = TenantArchiveFixedTableSqlProvider.class, method = "selectEmployeeQualification")
    List<EmployeeQualificationRow> selectEmployeeQualificationSql(
        @Param("scope") TenantTableRouteService.TenantArchiveTableReadScope scope);

    record EmployeeQualificationRow(Long employeeId, byte[] wxUserId, Long userId) {
        public EmployeeQualificationRow { wxUserId = wxUserId == null ? null : wxUserId.clone(); }
        @Override public byte[] wxUserId() { return wxUserId == null ? null : wxUserId.clone(); }
        @Override public String toString() { return "员工资格定位[内部]"; }
    }
    @SelectProvider(type = TenantArchiveFixedTableSqlProvider.class, method = "selectRows")
    List<Map<String, Object>> selectRowsSql(
        @Param("scope") TenantTableRouteService.TenantArchiveTableReadScope scope,
        @Param("logicalName") String logicalName
    );

    @SelectProvider(type = TenantArchiveFixedTableSqlProvider.class, method = "selectFirst")
    List<Map<String, Object>> selectFirstSql(
        @Param("scope") TenantTableRouteService.TenantArchiveTableReadScope scope,
        @Param("logicalName") String logicalName
    );

    @DeleteProvider(type = TenantArchiveFixedTableSqlProvider.class, method = "deleteRows")
    int deleteRowsSql(
        @Param("scope") TenantTableRouteService.TenantLifecycleTableDeleteScope scope,
        @Param("logicalName") String logicalName
    );

    static List<Map<String, Object>> readRows(
        TenantArchiveFixedTableMapper mapper,
        TenantTableRouteService.TenantArchiveTableReadScope scope,
        String logicalName
    ) {
        if (mapper == null || scope == null || logicalName == null) throw invalid();
        scope.checkCurrentAction();
        scope.beforeSql(logicalName);
        Throwable failure = null;
        try {
            return mapper.selectRowsSql(scope, logicalName);
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            try {
                scope.afterSql();
                scope.checkCurrentAction();
            } catch (RuntimeException | Error cleanupFailure) {
                if (failure != null) {
                    if (failure != cleanupFailure) failure.addSuppressed(cleanupFailure);
                }
                else throw cleanupFailure;
            }
        }
    }

    static List<EmployeeQualificationRow> lockEmployeeQualifications(TenantArchiveFixedTableMapper mapper,
            TenantTableRouteService.TenantArchiveTableReadScope scope) {
        if (mapper == null || scope == null) throw invalid();
        scope.checkCurrentAction();
        scope.beforeSql("employee");
        try {
            return mapper.selectEmployeeQualificationSql(scope);
        } finally {
            scope.afterSql();
            scope.checkCurrentAction();
        }
    }

    static boolean hasRows(
        TenantArchiveFixedTableMapper mapper,
        TenantTableRouteService.TenantArchiveTableReadScope scope,
        String logicalName
    ) {
        if (mapper == null || scope == null || logicalName == null) throw invalid();
        scope.checkCurrentAction();
        scope.beforeSql(logicalName);
        Throwable failure = null;
        try {
            List<Map<String, Object>> rows = mapper.selectFirstSql(scope, logicalName);
            scope.checkCurrentAction();
            return rows != null && !rows.isEmpty();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            try {
                scope.afterSql();
                scope.checkCurrentAction();
            } catch (RuntimeException | Error cleanupFailure) {
                if (failure != null) {
                    if (failure != cleanupFailure) failure.addSuppressed(cleanupFailure);
                }
                else throw cleanupFailure;
            }
        }
    }

    static int deleteRows(
        TenantArchiveFixedTableMapper mapper,
        TenantTableRouteService.TenantLifecycleTableDeleteScope scope,
        String logicalName
    ) {
        if (mapper == null || scope == null || logicalName == null) throw invalid();
        scope.checkCurrentAction();
        scope.beforeSql(logicalName);
        Throwable failure = null;
        try {
            return mapper.deleteRowsSql(scope, logicalName);
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            try {
                scope.afterSql();
                scope.checkCurrentAction();
            } catch (RuntimeException | Error cleanupFailure) {
                if (failure != null) {
                    if (failure != cleanupFailure) failure.addSuppressed(cleanupFailure);
                }
                else throw cleanupFailure;
            }
        }
    }

    private static TenantLifecycleFenceException invalid() {
        return new TenantLifecycleFenceException("固定企业表组归档SQL参数无效");
    }
}
