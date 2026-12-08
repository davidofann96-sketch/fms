package com.fms.asset;

import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

public interface FixedAssetAttachmentRepository {
    long nextId();

    AssetAttachment save(AssetAttachment attachment);

    List<AssetAttachment> findByAsset(long assetId);

    Optional<AssetAttachment> findById(long attachmentId);

    void delete(long attachmentId);

    default boolean supportsTransactionalWrites() {
        return false;
    }

    default long nextId(AssetBusinessScope scope) {
        if (scope != null) scope.checkCurrentAction();
        return nextId();
    }

    default AssetAttachment save(AssetBusinessScope scope, AssetAttachment attachment) {
        requireTenant(scope, attachment == null ? null : attachment.tenantCode());
        return save(attachment);
    }

    default List<AssetAttachment> findByAsset(AssetBusinessScope scope, String tenantCode, long assetId) {
        requireTenant(scope, tenantCode);
        return findByAsset(assetId).stream().filter(item -> tenantCode.equals(item.tenantCode())).toList();
    }

    default Optional<AssetAttachment> findById(AssetBusinessScope scope, String tenantCode,
        long assetId, long attachmentId) {
        requireTenant(scope, tenantCode);
        return findById(scope, tenantCode, attachmentId)
            .filter(item -> item.assetId() == assetId && tenantCode.equals(item.tenantCode()));
    }

    default Optional<AssetAttachment> findById(AssetBusinessScope scope, String tenantCode, long attachmentId) {
        requireTenant(scope, tenantCode);
        return findById(attachmentId).filter(item -> tenantCode.equals(item.tenantCode()));
    }

    default void delete(AssetBusinessScope scope, String tenantCode, long assetId, long attachmentId) {
        requireTenant(scope, tenantCode);
        if (findById(scope, tenantCode, assetId, attachmentId).isEmpty()) {
            throw new IllegalArgumentException("附件不属于当前企业资产");
        }
        delete(attachmentId);
    }

    private static void requireTenant(AssetBusinessScope scope, String tenantCode) {
        if (scope != null) {
            if (!Objects.equals(scope.getTenantCode(), tenantCode)) {
                throw new IllegalArgumentException("附件仓储企业与路由范围不一致");
            }
            scope.checkCurrentAction();
        }
    }
}
