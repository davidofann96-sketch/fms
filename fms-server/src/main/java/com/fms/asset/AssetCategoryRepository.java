package com.fms.asset;

import java.util.List;
import java.util.Optional;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantService.ProvisioningContext;

public interface AssetCategoryRepository {
    long nextId();

    AssetCategory save(AssetCategory category);

    List<AssetCategory> findByTenant(String tenantCode);

    Optional<AssetCategory> findByTenantAndCode(String tenantCode, String categoryCode);

    void delete(String tenantCode, String categoryCode);

    boolean isReferenced(String tenantCode, String categoryCode);

    void markReferenced(String tenantCode, String categoryCode);

    default List<AssetCategory> findByTenant(AssetBusinessScope scope, String tenantCode) {
        requireTenant(scope, tenantCode);
        return findByTenant(tenantCode);
    }

    /** 补初始化将发布持久组件结果，内存分类不能充当本企实际副本的依据。 */
    default List<AssetCategory> findPersistedForManualInitialization(AssetBusinessScope scope) {
        throw new TenantLifecycleFenceException("资产分类补初始化缺少本企持久写入器");
    }

    default Optional<AssetCategory> findByTenantAndCode(AssetBusinessScope scope, String tenantCode, String categoryCode) {
        requireTenant(scope, tenantCode);
        return findByTenantAndCode(tenantCode, categoryCode);
    }

    default AssetCategory save(AssetBusinessScope scope, AssetCategory category) {
        requireTenant(scope, category.tenantCode());
        return save(category);
    }

    default AssetCategory replace(AssetBusinessScope scope, AssetCategory current, AssetCategory changed) {
        if (!current.categoryCode().equals(changed.categoryCode())) {
            throw new TenantLifecycleFenceException("资产分类改码必须保持原分类身份");
        }
        return save(scope, changed);
    }

    default Creation saveNew(AssetBusinessScope scope, AssetCategory category) {
        return new Creation(save(scope, category), null);
    }

    record Creation(AssetCategory category, Long databaseGeneratedId) { }

    default void delete(AssetBusinessScope scope, String tenantCode, String categoryCode) {
        requireTenant(scope, tenantCode);
        delete(tenantCode, categoryCode);
    }

    default boolean isReferenced(AssetBusinessScope scope, String tenantCode, String categoryCode) {
        requireTenant(scope, tenantCode);
        return isReferenced(tenantCode, categoryCode);
    }

    record ReferenceCounts(long cards, long inventoryScopes, long inventoryItems) {
        boolean hasReferences() { return cards != 0 || inventoryScopes != 0 || inventoryItems != 0; }
    }

    default ReferenceCounts countReferences(AssetBusinessScope scope, String tenantCode, String categoryCode) {
        throw new TenantLifecycleFenceException("缺少资产分类引用读取能力");
    }

    default void markReferenced(AssetBusinessScope scope, String tenantCode, String categoryCode) {
        requireTenant(scope, tenantCode);
        markReferenced(tenantCode, categoryCode);
    }

    private static void requireTenant(AssetBusinessScope scope, String tenantCode) {
        if (scope != null && !scope.getTenantCode().equals(tenantCode)) {
            throw new TenantLifecycleFenceException("资产分类与可信企业范围不一致");
        }
    }

    default List<AssetCategory> findForProvisioning(ProvisioningContext context) {
        String tenantCode = context.tenantCode();
        context.requireTenantCode(tenantCode);
        return findByTenant(tenantCode);
    }

    default AssetCategory saveForProvisioning(ProvisioningContext context, AssetCategory category) {
        context.requireTenantCode(category.tenantCode());
        return save(category);
    }
}
