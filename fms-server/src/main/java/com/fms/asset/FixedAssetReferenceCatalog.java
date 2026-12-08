package com.fms.asset;

import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.util.Optional;

public interface FixedAssetReferenceCatalog {
    AssetCategory category(String tenantCode, String categoryCode);

    default AssetCategory category(AssetBusinessScope scope, String categoryCode) {
        throw new TenantLifecycleFenceException("固定资产分类读取必须使用当前资产操作范围");
    }

    boolean dimensionValueEnabled(String tenantCode, String dimensionCode, String valueCode);

    default boolean dimensionTypeEnabled(AssetBusinessScope scope, String dimensionCode) {
        throw new TenantLifecycleFenceException("固定资产维度类型读取必须使用当前资产操作范围");
    }

    default boolean dimensionValueEnabled(AssetBusinessScope scope, String dimensionCode, String valueCode) {
        throw new TenantLifecycleFenceException("固定资产维度值读取必须使用当前资产操作范围");
    }

    default FixedAssetDimensionBinding findDimensionBinding(AssetBusinessScope scope, String dimensionCode,
        String valueCode) {
        throw new TenantLifecycleFenceException("固定资产维度绑定必须使用当前卡片写入范围");
    }

    default String dimensionValueName(String tenantCode, String dimensionCode, String valueCode) {
        return valueCode;
    }

    default Optional<String> labelDepartmentName(AssetBusinessScope scope, FixedAsset asset) {
        throw new TenantLifecycleFenceException("资产标签使用部门必须读取当前受控资产范围");
    }
}
