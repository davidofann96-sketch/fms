package com.fms.asset;

import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

public interface FixedAssetRepository {
    long nextId();

    FixedAsset save(FixedAsset asset);

    List<FixedAsset> findByTenant(String tenantCode);

    Optional<FixedAsset> findById(long assetId);

    Optional<FixedAsset> findByTenantAndCode(String tenantCode, String assetCode);

    void delete(long assetId);

    List<String> dimensionConfig(String tenantCode);

    List<String> saveDimensionConfig(String tenantCode, List<String> dimensionCodes);

    default long nextId(AssetBusinessScope scope) {
        if (scope != null) scope.checkCurrentAction();
        return nextId();
    }

    default FixedAsset save(AssetBusinessScope scope, FixedAsset asset) {
        requireTenant(scope, asset == null ? null : asset.tenantCode());
        return save(asset);
    }

    default Creation saveNew(AssetBusinessScope scope, FixedAsset asset) {
        return new Creation(save(scope, asset), null);
    }

    record Creation(FixedAsset asset, Long databaseGeneratedId) { }

    default List<FixedAsset> findByTenant(AssetBusinessScope scope, String tenantCode) {
        requireTenant(scope, tenantCode);
        return findByTenant(tenantCode);
    }

    default Optional<FixedAsset> findById(AssetBusinessScope scope, String tenantCode, long assetId) {
        requireTenant(scope, tenantCode);
        return findById(assetId).filter(asset -> tenantCode.equals(asset.tenantCode()));
    }

    default Optional<FixedAsset> findByTenantAndCode(AssetBusinessScope scope, String tenantCode, String assetCode) {
        requireTenant(scope, tenantCode);
        return findByTenantAndCode(tenantCode, assetCode);
    }

    default void delete(AssetBusinessScope scope, String tenantCode, long assetId) {
        requireTenant(scope, tenantCode);
        delete(assetId);
    }

    default List<String> dimensionConfig(AssetBusinessScope scope, String tenantCode) {
        requireTenant(scope, tenantCode);
        return dimensionConfig(tenantCode);
    }

    default List<String> saveDimensionConfig(AssetBusinessScope scope, String tenantCode,
        List<String> dimensionCodes) {
        requireTenant(scope, tenantCode);
        return saveDimensionConfig(tenantCode, dimensionCodes);
    }

    private static void requireTenant(AssetBusinessScope scope, String tenantCode) {
        if (scope != null) {
            if (!Objects.equals(scope.getTenantCode(), tenantCode)) {
                throw new IllegalArgumentException("固定资产仓储企业与路由范围不一致");
            }
            scope.checkCurrentAction();
        }
    }
}
