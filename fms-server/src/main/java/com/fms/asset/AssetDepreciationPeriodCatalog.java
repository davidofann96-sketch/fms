package com.fms.asset;

import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;

@FunctionalInterface
public interface AssetDepreciationPeriodCatalog {
    boolean exists(String tenantCode, int year, int month);

    default boolean exists(AssetBusinessScope scope, int year, int month) {
        if (scope == null) throw new IllegalArgumentException("折旧期间读取作用域无效");
        return exists(scope.getTenantCode(), year, month);
    }
}
