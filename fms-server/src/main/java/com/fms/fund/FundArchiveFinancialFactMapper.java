package com.fms.fund;

import com.fms.tenant.TenantTableRouteService.TenantArchiveTableReadScope;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
interface FundArchiveFinancialFactMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$TenantArchiveTableReadScope@requireForSql(scope, 'fund_transaction')"/>
        <bind name="table" value="checked.getTable('fund_transaction')"/>
        SELECT 1 FROM `${table}` LIMIT 1
        </script>
        """)
    Integer hasTransaction(@Param("scope") TenantArchiveTableReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$TenantArchiveTableReadScope@requireForSql(scope, 'bank_reconciliation')"/>
        <bind name="table" value="checked.getTable('bank_reconciliation')"/>
        SELECT 1 FROM `${table}` LIMIT 1
        </script>
        """)
    Integer hasReconciliation(@Param("scope") TenantArchiveTableReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$TenantArchiveTableReadScope@requireForSql(scope, 'fund_voucher_task')"/>
        <bind name="table" value="checked.getTable('fund_voucher_task')"/>
        SELECT 1 FROM `${table}` WHERE success_count &gt; 0 LIMIT 1
        </script>
        """)
    Integer hasSuccessfulTask(@Param("scope") TenantArchiveTableReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$TenantArchiveTableReadScope@requireForSql(scope, 'fund_voucher_task_item')"/>
        <bind name="table" value="checked.getTable('fund_voucher_task_item')"/>
        SELECT 1 FROM `${table}` WHERE voucher_id &gt; 0 LIMIT 1
        </script>
        """)
    Integer hasTaskVoucher(@Param("scope") TenantArchiveTableReadScope scope);

    default boolean hasFacts(TenantArchiveTableReadScope scope) {
        if (scope == null) throw new IllegalArgumentException("资金归档读取作用域无效");
        return exists(scope, "fund_transaction", () -> hasTransaction(scope))
            || exists(scope, "bank_reconciliation", () -> hasReconciliation(scope))
            || exists(scope, "fund_voucher_task", () -> hasSuccessfulTask(scope))
            || exists(scope, "fund_voucher_task_item", () -> hasTaskVoucher(scope));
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
