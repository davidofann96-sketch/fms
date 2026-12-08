package com.fms.asset;

import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

/** 资产盘点只从企业盘点表读取和保存。 */
@Repository
@Profile("test")
class JdbcAssetInventoryRepository implements AssetInventoryRepository {
    private final AssetInventoryMapper mapper;

    JdbcAssetInventoryRepository(AssetInventoryMapper mapper) { this.mapper = mapper; }

    @Override
    public Creation createInventory(AssetBusinessScope scope, AssetInventoryRecord draft) {
        requireTenant(scope, draft == null ? null : draft.tenantCode());
        var row = AssetInventoryPersistenceRow.forInsert(draft);
        var key = new GeneratedAssetId();
        if (sql(scope, () -> mapper.insertInventory(scope, row, key)) != 1) throw invalid();
        Long id = key.getValue();
        if (id == null || id <= 0) throw invalid();
        var expected = draft.withIssuedId(id);
        var numbered = AssetInventoryPersistenceRow.from(expected);
        if (sql(scope, () -> mapper.issueInventoryNumber(scope, numbered)) != 1) throw invalid();
        var actual = findInventory(scope, scope.getTenantCode(), id).orElseThrow(JdbcAssetInventoryRepository::invalid);
        if (!expected.equals(actual)) throw invalid();
        return new Creation(actual, id);
    }

    @Override
    public AssetInventoryItem createItem(AssetBusinessScope scope, AssetInventoryItem draft) {
        requireTenant(scope, draft == null ? null : draft.tenantCode());
        var row = AssetInventoryItemPersistenceRow.forInsert(draft);
        if (sql(scope, () -> mapper.selectInventory(scope, row.inventoryId())) == null) throw invalid();
        var key = new GeneratedAssetId();
        if (sql(scope, () -> mapper.insertItem(scope, row, key)) != 1) throw invalid();
        Long id = key.getValue();
        if (id == null || id <= 0) throw invalid();
        var numbered = AssetInventoryItemPersistenceRow.from(draft.withIssuedId(id));
        if (draft.assetId() == 0 && sql(scope, () -> mapper.issueSurplusAssetCode(scope, numbered)) != 1) throw invalid();
        return requireWrittenItem(scope, numbered);
    }

    @Override
    public AssetInventoryRecord saveInventory(AssetBusinessScope scope, AssetInventoryRecord inventory) {
        requireTenant(scope, inventory == null ? null : inventory.tenantCode());
        AssetInventoryPersistenceRow row;
        try { row = AssetInventoryPersistenceRow.from(inventory); }
        catch (IllegalArgumentException invalidRow) { throw invalid(); }
        if (sql(scope, () -> mapper.updateInventory(scope, row)) != 1) throw invalid();
        return toRecord(row, scope.getTenantCode());
    }

    @Override
    public AssetInventoryItem saveItem(AssetBusinessScope scope, AssetInventoryItem item) {
        requireTenant(scope, item == null ? null : item.tenantCode());
        AssetInventoryItemPersistenceRow row;
        try { row = AssetInventoryItemPersistenceRow.from(item); }
        catch (IllegalArgumentException invalidRow) { throw invalid(); }
        if (sql(scope, () -> mapper.selectInventory(scope, row.inventoryId())) == null) throw invalid();
        if (sql(scope, () -> mapper.updateItem(scope, row)) != 1) throw invalid();
        return requireWrittenItem(scope, row);
    }

    private AssetInventoryItem requireWrittenItem(AssetBusinessScope scope, AssetInventoryItemPersistenceRow row) {
        String tenantCode = scope.getTenantCode();
        var expected = toItem(row, tenantCode);
        var actual = findItem(scope, tenantCode, row.id()).orElseThrow(JdbcAssetInventoryRepository::invalid);
        if (!expected.equals(actual)) throw invalid();
        return actual;
    }

    @Override
    public List<AssetInventoryRecord> findByTenant(AssetBusinessScope scope, String tenantCode) {
        requireTenant(scope, tenantCode);
        List<AssetInventoryPersistenceRow> rows = sql(scope, () -> mapper.selectInventories(scope));
        if (rows == null || rows.stream().anyMatch(row -> row == null)) throw invalid();
        return rows.stream().map(row -> toRecord(row, tenantCode)).toList();
    }

    @Override
    public List<AssetInventoryItem> findItemsByTenant(AssetBusinessScope scope, String tenantCode) {
        requireTenant(scope, tenantCode);
        List<AssetInventoryItemPersistenceRow> rows = sql(scope, () -> mapper.selectAllItems(scope));
        if (rows == null || rows.stream().anyMatch(row -> row == null)) throw invalid();
        return rows.stream().map(row -> toItem(row, tenantCode)).toList();
    }

    @Override
    public Optional<AssetInventoryRecord> findInventory(AssetBusinessScope scope, String tenantCode, long inventoryId) {
        requireTenant(scope, tenantCode);
        return Optional.ofNullable(sql(scope, () -> mapper.selectInventory(scope, inventoryId)))
            .map(row -> toRecord(row, tenantCode));
    }

    @Override
    public List<AssetInventoryItem> findItems(AssetBusinessScope scope, String tenantCode, long inventoryId) {
        requireTenant(scope, tenantCode);
        List<AssetInventoryItemPersistenceRow> rows = sql(scope, () -> mapper.selectItems(scope, inventoryId));
        if (rows == null || rows.stream().anyMatch(row -> row == null)) throw invalid();
        return rows.stream().map(row -> toItem(row, tenantCode)).toList();
    }

    @Override
    public Optional<AssetInventoryItem> findItem(AssetBusinessScope scope, String tenantCode, long itemId) {
        requireTenant(scope, tenantCode);
        return Optional.ofNullable(sql(scope, () -> mapper.selectItem(scope, itemId)))
            .map(row -> toItem(row, tenantCode));
    }

    @Override public long nextInventoryId() { throw invalid(); }
    @Override public long nextItemId() { throw invalid(); }
    @Override public AssetInventoryRecord saveInventory(AssetInventoryRecord inventory) { throw invalid(); }
    @Override public AssetInventoryItem saveItem(AssetInventoryItem item) { throw invalid(); }
    @Override public List<AssetInventoryRecord> findByTenant(String tenantCode) { throw invalid(); }
    @Override public List<AssetInventoryItem> findItemsByTenant(String tenantCode) { throw invalid(); }
    @Override public Optional<AssetInventoryRecord> findInventory(long inventoryId) { throw invalid(); }
    @Override public List<AssetInventoryItem> findItems(long inventoryId) { throw invalid(); }
    @Override public Optional<AssetInventoryItem> findItem(long itemId) { throw invalid(); }

    private static AssetInventoryRecord toRecord(AssetInventoryPersistenceRow row, String tenantCode) {
        try { return row.toRecord(tenantCode); }
        catch (IllegalArgumentException invalidRow) { throw invalid(); }
    }

    private static AssetInventoryItem toItem(AssetInventoryItemPersistenceRow row, String tenantCode) {
        try { return row.toItem(tenantCode); }
        catch (IllegalArgumentException invalidRow) { throw invalid(); }
    }

    private static void requireTenant(AssetBusinessScope scope, String tenantCode) {
        if (scope == null || tenantCode == null || !tenantCode.equals(scope.getTenantCode())) throw invalid();
        scope.checkCurrentAction();
    }

    private static <T> T sql(AssetBusinessScope scope, Supplier<T> query) {
        scope.beforeSql();
        try { return query.get(); }
        finally { scope.afterSql(); }
    }

    private static TenantLifecycleFenceException invalid() {
        return new TenantLifecycleFenceException("资产盘点存取未取得有效企业范围或完整盘点事实");
    }
}
