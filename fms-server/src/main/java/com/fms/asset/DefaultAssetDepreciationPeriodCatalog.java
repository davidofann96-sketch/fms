package com.fms.asset;

import com.fms.period.AccountingPeriodService;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import org.springframework.stereotype.Component;

@Component
public class DefaultAssetDepreciationPeriodCatalog implements AssetDepreciationPeriodCatalog {
    private final AccountingPeriodService periodService;

    public DefaultAssetDepreciationPeriodCatalog(AccountingPeriodService periodService) {
        this.periodService = periodService;
    }

    @Override
    public boolean exists(String tenantCode, int year, int month) {
        return periodService.list(tenantCode, year, "").periods().stream()
            .anyMatch(period -> period.month() == month && !"停用".equals(period.status()));
    }

    @Override
    public boolean exists(AssetBusinessScope scope, int year, int month) {
        return periodService.list(scope, year, "").periods().stream()
            .anyMatch(period -> period.month() == month && !"停用".equals(period.status()));
    }
}
