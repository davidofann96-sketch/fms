package com.fms.asset;

import com.fms.tenant.TenantTableRouteService.TenantArchiveTableReadScope;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
interface AssetArchiveFinancialFactMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$TenantArchiveTableReadScope@requireForSql(scope, 'fixed_asset')"/>
        <bind name="table" value="checked.getTable('fixed_asset')"/>
        SELECT 1 FROM `${table}` LIMIT 1
        </script>
        """)
    Integer hasFixedAsset(@Param("scope") TenantArchiveTableReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$TenantArchiveTableReadScope@requireForSql(scope, 'depreciation_batch')"/>
        <bind name="table" value="checked.getTable('depreciation_batch')"/>
        SELECT 1 FROM `${table}` LIMIT 1
        </script>
        """)
    Integer hasDepreciationBatch(@Param("scope") TenantArchiveTableReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$TenantArchiveTableReadScope@requireForSql(scope, 'asset_disposal')"/>
        <bind name="table" value="checked.getTable('asset_disposal')"/>
        SELECT 1 FROM `${table}` LIMIT 1
        </script>
        """)
    Integer hasDisposal(@Param("scope") TenantArchiveTableReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$TenantArchiveTableReadScope@requireForSql(scope, 'asset_workload')"/>
        <bind name="table" value="checked.getTable('asset_workload')"/>
        SELECT 1 FROM `${table}` LIMIT 1
        </script>
        """)
    Integer hasWorkload(@Param("scope") TenantArchiveTableReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$TenantArchiveTableReadScope@requireForSql(scope, 'asset_inventory_item')"/>
        <bind name="table" value="checked.getTable('asset_inventory_item')"/>
        SELECT 1 FROM `${table}` LIMIT 1
        </script>
        """)
    Integer hasInventoryItem(@Param("scope") TenantArchiveTableReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$TenantArchiveTableReadScope@requireForSql(scope, 'asset_inventory')"/>
        <bind name="table" value="checked.getTable('asset_inventory')"/>
        SELECT 1 FROM `${table}` WHERE status IS NULL OR UPPER(status) &lt;&gt; 'DRAFT' LIMIT 1
        </script>
        """)
    Integer hasNonDraftInventory(@Param("scope") TenantArchiveTableReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$TenantArchiveTableReadScope@requireForSql(scope, 'asset_depreciation_task')"/>
        <bind name="table" value="checked.getTable('asset_depreciation_task')"/>
        SELECT 1 FROM `${table}` WHERE batch_id &gt; 0 OR voucher_id &gt; 0 LIMIT 1
        </script>
        """)
    Integer hasTaskOutput(@Param("scope") TenantArchiveTableReadScope scope);

    default boolean hasFacts(TenantArchiveTableReadScope scope) {
        if (scope == null) throw new IllegalArgumentException("固定资产归档读取作用域无效");
        return exists(scope, "fixed_asset", () -> hasFixedAsset(scope))
            || exists(scope, "depreciation_batch", () -> hasDepreciationBatch(scope))
            || exists(scope, "asset_disposal", () -> hasDisposal(scope))
            || exists(scope, "asset_workload", () -> hasWorkload(scope))
            || exists(scope, "asset_inventory_item", () -> hasInventoryItem(scope))
            || exists(scope, "asset_inventory", () -> hasNonDraftInventory(scope))
            || exists(scope, "asset_depreciation_task", () -> hasTaskOutput(scope));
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
