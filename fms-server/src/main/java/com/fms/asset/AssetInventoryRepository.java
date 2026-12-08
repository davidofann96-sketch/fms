package com.fms.asset;

import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

public interface AssetInventoryRepository {
    long nextInventoryId();

    long nextItemId();

    AssetInventoryRecord saveInventory(AssetInventoryRecord inventory);

    AssetInventoryItem saveItem(AssetInventoryItem item);

    List<AssetInventoryRecord> findByTenant(String tenantCode);

    /** Lists inventory items owned by a tenant, including orphan items without a head. */
    List<AssetInventoryItem> findItemsByTenant(String tenantCode);

    Optional<AssetInventoryRecord> findInventory(long inventoryId);

    List<AssetInventoryItem> findItems(long inventoryId);

    Optional<AssetInventoryItem> findItem(long itemId);

    default long nextInventoryId(AssetBusinessScope scope) {
        if (scope != null) scope.checkCurrentAction();
        return nextInventoryId();
    }

    default long nextItemId(AssetBusinessScope scope) {
        if (scope != null) scope.checkCurrentAction();
        return nextItemId();
    }

    default AssetInventoryRecord saveInventory(AssetBusinessScope scope, AssetInventoryRecord inventory) {
        requireTenant(scope, inventory == null ? null : inventory.tenantCode());
        return saveInventory(inventory);
    }

    record Creation(AssetInventoryRecord inventory, Long databaseGeneratedId) { }

    default Creation createInventory(AssetBusinessScope scope, AssetInventoryRecord draft) {
        requireTenant(scope, draft.tenantCode());
        var id = nextInventoryId(scope);
        return new Creation(saveInventory(scope, draft.withIssuedId(id)), null);
    }

    default AssetInventoryItem saveItem(AssetBusinessScope scope, AssetInventoryItem item) {
        requireTenant(scope, item == null ? null : item.tenantCode());
        return saveItem(item);
    }

    default AssetInventoryItem createItem(AssetBusinessScope scope, AssetInventoryItem draft) {
        requireTenant(scope, draft.tenantCode());
        return saveItem(scope, draft.withIssuedId(nextItemId(scope)));
    }

    default List<AssetInventoryRecord> findByTenant(AssetBusinessScope scope, String tenantCode) {
        requireTenant(scope, tenantCode);
        return findByTenant(tenantCode);
    }

    default List<AssetInventoryItem> findItemsByTenant(AssetBusinessScope scope, String tenantCode) {
        requireTenant(scope, tenantCode);
        return findItemsByTenant(tenantCode);
    }

    default Optional<AssetInventoryRecord> findInventory(AssetBusinessScope scope, String tenantCode,
        long inventoryId) {
        requireTenant(scope, tenantCode);
        return findInventory(inventoryId).filter(item -> tenantCode.equals(item.tenantCode()));
    }

    default List<AssetInventoryItem> findItems(AssetBusinessScope scope, String tenantCode, long inventoryId) {
        requireTenant(scope, tenantCode);
        return findItems(inventoryId).stream().filter(item -> tenantCode.equals(item.tenantCode())).toList();
    }

    default Optional<AssetInventoryItem> findItem(AssetBusinessScope scope, String tenantCode, long itemId) {
        requireTenant(scope, tenantCode);
        return findItem(itemId).filter(item -> tenantCode.equals(item.tenantCode()));
    }

    private static void requireTenant(AssetBusinessScope scope, String tenantCode) {
        if (scope != null) {
            if (!Objects.equals(scope.getTenantCode(), tenantCode)) {
                throw new IllegalArgumentException("资产盘点仓储企业与路由范围不一致");
            }
            scope.checkCurrentAction();
        }
    }
}
