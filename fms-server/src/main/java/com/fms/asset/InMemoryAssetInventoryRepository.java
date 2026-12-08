package com.fms.asset;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!test")
public class InMemoryAssetInventoryRepository implements AssetInventoryRepository {
    private final Map<Long, AssetInventoryRecord> inventories = new LinkedHashMap<>();
    private final Map<Long, AssetInventoryItem> items = new LinkedHashMap<>();
    private long inventorySequence;
    private long itemSequence;

    @Override
    public synchronized long nextInventoryId() {
        return ++inventorySequence;
    }

    @Override
    public synchronized long nextItemId() {
        return ++itemSequence;
    }

    @Override
    public synchronized AssetInventoryRecord saveInventory(AssetInventoryRecord inventory) {
        inventorySequence = Math.max(inventorySequence, inventory.inventoryId());
        inventories.put(inventory.inventoryId(), inventory);
        return inventory;
    }

    @Override
    public synchronized AssetInventoryItem saveItem(AssetInventoryItem item) {
        itemSequence = Math.max(itemSequence, item.itemId());
        items.put(item.itemId(), item);
        return item;
    }

    @Override
    public synchronized List<AssetInventoryRecord> findByTenant(String tenantCode) {
        return inventories.values().stream()
            .filter(inventory -> inventory.tenantCode().equals(tenantCode))
            .toList();
    }

    @Override
    public synchronized List<AssetInventoryItem> findItemsByTenant(String tenantCode) {
        return items.values().stream()
            .filter(item -> item.tenantCode().equals(tenantCode))
            .toList();
    }

    @Override
    public synchronized Optional<AssetInventoryRecord> findInventory(long inventoryId) {
        return Optional.ofNullable(inventories.get(inventoryId));
    }

    @Override
    public synchronized List<AssetInventoryItem> findItems(long inventoryId) {
        return items.values().stream()
            .filter(item -> item.inventoryId() == inventoryId)
            .toList();
    }

    @Override
    public synchronized Optional<AssetInventoryItem> findItem(long itemId) {
        return Optional.ofNullable(items.get(itemId));
    }
}
