package com.fms.asset;

import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

public interface AssetDisposalRepository {
    long nextId();

    AssetDisposalRecord save(AssetDisposalRecord record);

    Optional<AssetDisposalRecord> findById(String tenantCode, long disposalId);

    Optional<AssetDisposalRecord> findByAssetId(String tenantCode, long assetId);

    List<AssetDisposalRecord> findByTenant(String tenantCode);

    default long nextId(AssetBusinessScope scope) {
        if (scope != null) scope.checkCurrentAction();
        return nextId();
    }

    default AssetDisposalRecord save(AssetBusinessScope scope, AssetDisposalRecord record) {
        requireTenant(scope, record == null ? null : record.tenantCode());
        return save(record);
    }

    default Optional<AssetDisposalRecord> findById(AssetBusinessScope scope, String tenantCode, long disposalId) {
        requireTenant(scope, tenantCode);
        return findById(tenantCode, disposalId);
    }

    default Optional<AssetDisposalRecord> findByAssetId(AssetBusinessScope scope, String tenantCode, long assetId) {
        requireTenant(scope, tenantCode);
        return findByAssetId(tenantCode, assetId);
    }

    default List<AssetDisposalRecord> findByTenant(AssetBusinessScope scope, String tenantCode) {
        requireTenant(scope, tenantCode);
        return findByTenant(tenantCode);
    }

    private static void requireTenant(AssetBusinessScope scope, String tenantCode) {
        if (scope != null) {
            if (!Objects.equals(scope.getTenantCode(), tenantCode)) {
                throw new IllegalArgumentException("资产处置仓储企业与路由范围不一致");
            }
            scope.checkCurrentAction();
        }
    }
}
