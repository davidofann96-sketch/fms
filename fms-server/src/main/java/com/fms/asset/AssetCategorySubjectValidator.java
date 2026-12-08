package com.fms.asset;

import com.fms.tenant.TenantService;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;

@FunctionalInterface
public interface AssetCategorySubjectValidator {
    boolean isEnabledLeafAssetSubject(String tenantCode, int year, String subjectCode);

    default boolean isEnabledLeafAssetSubject(AssetBusinessScope scope, String tenantCode, int year, String subjectCode) {
        return isEnabledLeafAssetSubject(tenantCode, year, subjectCode);
    }

    /**
     * 企业创建事务尚未落生命周期围栏时使用的受控校验入口。
     * 既有实现默认回到普通入口；真实 Spring 实现会覆盖该方法以复用创建能力。
     */
    default boolean isEnabledLeafAssetSubject(
        TenantService.ProvisioningContext provisioningContext,
        int year,
        String subjectCode
    ) {
        return isEnabledLeafAssetSubject(provisioningContext.tenantCode(), year, subjectCode);
    }
}
