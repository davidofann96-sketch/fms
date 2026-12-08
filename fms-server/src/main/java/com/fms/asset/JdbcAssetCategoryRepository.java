package com.fms.asset;

import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantService.ProvisioningContext;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

/** 分类主事实与卡片引用均读写当前企业固定表，不装载旧JSON或维护引用缓存。 */
@Repository
@Profile("test")
class JdbcAssetCategoryRepository implements AssetCategoryRepository {
    private final AssetCategoryMapper mapper;

    JdbcAssetCategoryRepository(AssetCategoryMapper mapper) {
        this.mapper = mapper;
    }

    /** 编号由本企业表的AUTO_INCREMENT在插入时分配。 */
    @Override public long nextId() { return 0; }

    @Override
    public List<AssetCategory> findPersistedForManualInitialization(AssetBusinessScope scope) {
        return findByTenant(scope, scope.getTenantCode());
    }

    @Override
    public List<AssetCategory> findByTenant(AssetBusinessScope scope, String tenantCode) {
        requireTenant(scope, tenantCode);
        List<AssetCategoryPersistenceRow> rows = sql(scope, () -> mapper.selectAll(scope));
        if (rows == null || rows.stream().anyMatch(row -> row == null)) throw invalid();
        return rows.stream().map(row -> category(row, tenantCode)).toList();
    }

    @Override
    public Optional<AssetCategory> findByTenantAndCode(AssetBusinessScope scope, String tenantCode, String categoryCode) {
        requireTenant(scope, tenantCode);
        AssetCategoryPersistenceRow row = sql(scope, () -> mapper.selectOne(scope, AssetCategoryPersistenceRow.code(categoryCode)));
        if (row == null) return Optional.empty();
        AssetCategory category = category(row, tenantCode);
        if (!category.categoryCode().equals(categoryCode)) throw invalid();
        return Optional.of(category);
    }

    @Override
    public AssetCategory save(AssetBusinessScope scope, AssetCategory category) {
        if (category == null) throw invalid();
        if (category.categoryId() == 0) return saveNew(scope, category).category();
        requireTenant(scope, category.tenantCode());
        AssetCategoryPersistenceRow row = AssetCategoryPersistenceRow.from(category);
        if (sql(scope, () -> mapper.update(scope, row)) != 1) throw invalid();
        return readWrittenCategory(scope, category, category.categoryId());
    }

    @Override
    public Creation saveNew(AssetBusinessScope scope, AssetCategory category) {
        if (category == null || category.categoryId() != 0) throw invalid();
        requireTenant(scope, category.tenantCode());
        AssetCategoryPersistenceRow row = AssetCategoryPersistenceRow.from(category);
        GeneratedAssetId key = new GeneratedAssetId();
        if (sql(scope, () -> mapper.insert(scope, row, key)) != 1) throw invalid();
        Long id = key.getValue();
        if (id == null || id <= 0) throw invalid();
        return new Creation(readWrittenCategory(scope, category, id), id);
    }

    @Override
    public AssetCategory replace(AssetBusinessScope scope, AssetCategory current, AssetCategory changed) {
        requireTenant(scope, current.tenantCode());
        if (!current.tenantCode().equals(changed.tenantCode()) || current.categoryId() != changed.categoryId()) throw invalid();
        var row = AssetCategoryPersistenceRow.from(changed);
        var originalCode = AssetCategoryPersistenceRow.code(current.categoryCode());
        if (sql(scope, () -> mapper.updateByOriginalCode(scope, row, originalCode)) != 1) throw invalid();
        if (!current.categoryCode().equals(changed.categoryCode())
            && findByTenantAndCode(scope, current.tenantCode(), current.categoryCode()).isPresent()) throw invalid();
        return readWrittenCategory(scope, changed, current.categoryId());
    }

    private AssetCategory readWrittenCategory(AssetBusinessScope scope, AssetCategory category, long writtenId) {
        AssetCategory saved = findByTenantAndCode(scope, category.tenantCode(), category.categoryCode()).orElseThrow(
            JdbcAssetCategoryRepository::invalid);
        if (writtenId != saved.categoryId()) throw invalid();
        return saved;
    }

    @Override
    public void delete(AssetBusinessScope scope, String tenantCode, String categoryCode) {
        requireTenant(scope, tenantCode);
        if (sql(scope, () -> mapper.delete(scope, AssetCategoryPersistenceRow.code(categoryCode))) != 1) throw invalid();
    }

    @Override
    public boolean isReferenced(AssetBusinessScope scope, String tenantCode, String categoryCode) {
        return countReferences(scope, tenantCode, categoryCode).hasReferences();
    }

    @Override
    public ReferenceCounts countReferences(AssetBusinessScope scope, String tenantCode, String categoryCode) {
        requireTenant(scope, tenantCode);
        ReferenceCounts counts = sql(scope, () -> mapper.countReferences(scope, AssetCategoryPersistenceRow.code(categoryCode)));
        if (counts == null || counts.cards() < 0 || counts.inventoryScopes() < 0 || counts.inventoryItems() < 0) throw invalid();
        return counts;
    }

    @Override
    public void markReferenced(AssetBusinessScope scope, String tenantCode, String categoryCode) {
        // 引用由真实卡片保存，本入口只确认分类存在，不再制造永久引用标记。
        findByTenantAndCode(scope, tenantCode, categoryCode).orElseThrow(JdbcAssetCategoryRepository::invalid);
    }

    @Override public AssetCategory save(AssetCategory category) { throw invalid(); }
    @Override public List<AssetCategory> findByTenant(String tenantCode) { throw invalid(); }
    @Override public Optional<AssetCategory> findByTenantAndCode(String tenantCode, String categoryCode) { throw invalid(); }
    @Override public void delete(String tenantCode, String categoryCode) { throw invalid(); }
    @Override public boolean isReferenced(String tenantCode, String categoryCode) { throw invalid(); }
    @Override public void markReferenced(String tenantCode, String categoryCode) { throw invalid(); }

    @Override
    public List<AssetCategory> findForProvisioning(ProvisioningContext context) {
        String tenantCode = context.tenantCode();
        context.requireTenantCode(tenantCode);
        List<AssetCategoryPersistenceRow> rows;
        try { rows = mapper.selectForProvisioning(context); }
        finally { context.requireTenantCode(tenantCode); }
        if (rows == null || rows.stream().anyMatch(row -> row == null)) throw invalid();
        return rows.stream().map(row -> category(row, tenantCode)).toList();
    }

    @Override
    public AssetCategory saveForProvisioning(ProvisioningContext context, AssetCategory category) {
        context.requireTenantCode(category.tenantCode());
        AssetCategoryPersistenceRow row = AssetCategoryPersistenceRow.from(category);
        if (row.id() != null) throw invalid();
        int affected;
        try { affected = mapper.insertForProvisioning(context, row); }
        finally { context.requireTenantCode(category.tenantCode()); }
        if (affected != 1) throw invalid();
        return findForProvisioning(context).stream().filter(saved -> saved.categoryCode().equals(category.categoryCode()))
            .findFirst().orElseThrow(JdbcAssetCategoryRepository::invalid);
    }

    private static void requireTenant(AssetBusinessScope scope, String tenantCode) {
        if (scope == null || !scope.getTenantCode().equals(tenantCode)) throw invalid();
        scope.checkCurrentAction();
    }

    private static <T> T sql(AssetBusinessScope scope, Supplier<T> query) {
        scope.beforeSql();
        try { return query.get(); }
        finally { scope.afterSql(); }
    }

    private static AssetCategory category(AssetCategoryPersistenceRow row, String tenantCode) {
        try { return row.category(tenantCode); }
        catch (IllegalArgumentException invalidRow) { throw invalid(); }
    }

    private static TenantLifecycleFenceException invalid() {
        return new TenantLifecycleFenceException("资产分类存取未取得有效企业范围或完整分类事实");
    }
}
