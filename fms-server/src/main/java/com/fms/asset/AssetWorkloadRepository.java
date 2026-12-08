package com.fms.asset;

import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

public interface AssetWorkloadRepository {
    AssetWorkload save(AssetWorkload workload);

    List<AssetWorkload> findByTenant(String tenantCode);

    Optional<AssetWorkload> find(String tenantCode, long assetId, int year, int month);

    List<AssetWorkload> findByPeriod(String tenantCode, int year, int month);

    BigDecimal sumExcept(String tenantCode, long assetId, int excludedYear, int excludedMonth);

    default AssetWorkload save(AssetBusinessScope scope, AssetWorkload workload) {
        requireTenant(scope, workload == null ? null : workload.tenantCode());
        return save(workload);
    }

    default List<AssetWorkload> findByTenant(AssetBusinessScope scope, String tenantCode) {
        requireTenant(scope, tenantCode);
        return findByTenant(tenantCode);
    }

    default Optional<AssetWorkload> find(AssetBusinessScope scope, String tenantCode, long assetId,
        int year, int month) {
        requireTenant(scope, tenantCode);
        return find(tenantCode, assetId, year, month);
    }

    default List<AssetWorkload> findByPeriod(AssetBusinessScope scope, String tenantCode, int year, int month) {
        requireTenant(scope, tenantCode);
        return findByPeriod(tenantCode, year, month);
    }

    default BigDecimal sumExcept(AssetBusinessScope scope, String tenantCode, long assetId,
        int excludedYear, int excludedMonth) {
        requireTenant(scope, tenantCode);
        return sumExcept(tenantCode, assetId, excludedYear, excludedMonth);
    }

    private static void requireTenant(AssetBusinessScope scope, String tenantCode) {
        if (scope != null) {
            if (!Objects.equals(scope.getTenantCode(), tenantCode)) {
                throw new IllegalArgumentException("工作量仓储企业与路由范围不一致");
            }
            scope.checkCurrentAction();
        }
    }
}
