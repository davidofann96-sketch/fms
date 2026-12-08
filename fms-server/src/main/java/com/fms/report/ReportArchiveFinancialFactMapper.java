package com.fms.report;

import com.fms.tenant.TenantTableRouteService.TenantArchiveTableReadScope;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
interface ReportArchiveFinancialFactMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$TenantArchiveTableReadScope@requireForSql(scope, 'financial_report_snapshot')"/>
        <bind name="table" value="checked.getTable('financial_report_snapshot')"/>
        SELECT 1 FROM `${table}` LIMIT 1
        </script>
        """)
    Integer hasSnapshot(@Param("scope") TenantArchiveTableReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$TenantArchiveTableReadScope@requireForSql(scope, 'cash_flow_manual_item')"/>
        <bind name="table" value="checked.getTable('cash_flow_manual_item')"/>
        SELECT 1 FROM `${table}` LIMIT 1
        </script>
        """)
    Integer hasManualCashFlowItem(@Param("scope") TenantArchiveTableReadScope scope);

    default boolean hasFacts(TenantArchiveTableReadScope scope) {
        if (scope == null) throw new IllegalArgumentException("报表归档读取作用域无效");
        return exists(scope, "financial_report_snapshot", () -> hasSnapshot(scope))
            || exists(scope, "cash_flow_manual_item", () -> hasManualCashFlowItem(scope));
    }

    private static boolean exists(TenantArchiveTableReadScope scope, String logicalName, Supplier<Integer> query) {
        scope.checkCurrentAction();
        scope.beforeSql(logicalName);
        Throwable failure = null;
        try {
            Integer found = query.get();
            scope.checkCurrentAction();
            return found != null;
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
                } else throw cleanupFailure;
            }
        }
    }
}
