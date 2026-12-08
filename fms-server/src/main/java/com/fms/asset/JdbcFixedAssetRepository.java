package com.fms.asset;

import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

/** 固定资产事实只从企业固定表读取，不再装载或保存旧JSON状态。 */
@Repository
@Profile("test")
class JdbcFixedAssetRepository implements FixedAssetRepository {
    private final FixedAssetMapper mapper;

    JdbcFixedAssetRepository(FixedAssetMapper mapper) { this.mapper = mapper; }

    @Override
    public long nextId(AssetBusinessScope scope) {
        requireTenant(scope, scope == null ? null : scope.getTenantCode());
        return 0;
    }

    @Override
    public Creation saveNew(AssetBusinessScope scope, FixedAsset asset) {
        if (asset == null || asset.assetId() != 0) throw invalid();
        FixedAsset saved = save(scope, asset);
        return new Creation(saved, saved.assetId());
    }

    @Override
    public FixedAsset save(AssetBusinessScope scope, FixedAsset asset) {
        if (asset == null) throw invalid();
        requireTenant(scope, asset.tenantCode());
        FixedAssetPersistenceRow value;
        try { value = FixedAssetPersistenceRow.from(asset); }
        catch (IllegalArgumentException invalidRow) { throw invalid(); }
        FixedAssetPersistenceRow savedRow;
        boolean writeDimensions;
        int affected;
        if (value.id() == null) {
            GeneratedAssetId key = new GeneratedAssetId();
            affected = sql(scope, () -> mapper.insert(scope, value, key));
            if (key.getValue() == null) throw invalid();
            try { savedRow = value.withId(key.getValue()); }
            catch (IllegalArgumentException invalidId) { throw invalid(); }
            writeDimensions = true;
        } else {
            FixedAssetPersistenceRow currentRow = sql(scope, () -> mapper.selectById(scope, value.id()));
            if (currentRow == null) throw invalid();
            FixedAsset current = assetWithDimensions(scope, scope.getTenantCode(), currentRow);
            writeDimensions = !Objects.equals(current.dimensions(), asset.dimensions())
                || !current.dimensionBindings().equals(asset.dimensionBindings());
            affected = sql(scope, () -> mapper.update(scope, value));
            savedRow = value;
        }
        if (affected != 1) throw invalid();
        if (writeDimensions && value.id() != null) {
            int removed = sql(scope, () -> mapper.deleteDimensions(scope, savedRow.id()));
            if (removed < 0) throw invalid();
        }
        if (writeDimensions && asset.dimensions() != null) {
            for (Map.Entry<String, String> dimension : asset.dimensions().entrySet()) {
                FixedAssetDimensionPersistenceRow dimensionRow;
                try { dimensionRow = FixedAssetDimensionPersistenceRow.of(savedRow.id(), dimension,
                    asset.dimensionBindings().get(dimension.getKey())); }
                catch (IllegalArgumentException invalidRow) { throw invalid(); }
                if (sql(scope, () -> mapper.insertDimension(scope, dimensionRow)) != 1) throw invalid();
            }
        }
        return assetWithDimensions(scope, scope.getTenantCode(), savedRow);
    }

    @Override
    public List<FixedAsset> findByTenant(AssetBusinessScope scope, String tenantCode) {
        requireTenant(scope, tenantCode);
        List<FixedAssetPersistenceRow> rows = sql(scope, () -> mapper.selectAll(scope));
        List<FixedAssetDimensionPersistenceRow> dimensions = sql(scope, () -> mapper.selectAllDimensions(scope));
        if (rows == null || dimensions == null || rows.stream().anyMatch(row -> row == null)
            || dimensions.stream().anyMatch(row -> row == null)) throw invalid();
        Map<Long, FixedAssetPersistenceRow> byId = new LinkedHashMap<>();
        for (FixedAssetPersistenceRow row : rows) {
            if (row.id() == null || byId.putIfAbsent(row.id(), row) != null) throw invalid();
        }
        Map<Long, List<FixedAssetDimensionPersistenceRow>> byAsset = new LinkedHashMap<>();
        for (FixedAssetDimensionPersistenceRow row : dimensions) {
            if (!byId.containsKey(row.assetId())) throw invalid();
            byAsset.computeIfAbsent(row.assetId(), ignored -> new ArrayList<>()).add(row);
        }
        return rows.stream().map(row -> asset(row, tenantCode, byAsset.getOrDefault(row.id(), List.of()))).toList();
    }

    @Override
    public Optional<FixedAsset> findById(AssetBusinessScope scope, String tenantCode, long assetId) {
        requireTenant(scope, tenantCode);
        FixedAssetPersistenceRow row = sql(scope, () -> mapper.selectById(scope, assetId));
        return row == null ? Optional.empty() : Optional.of(assetWithDimensions(scope, tenantCode, row));
    }

    @Override
    public Optional<FixedAsset> findByTenantAndCode(AssetBusinessScope scope, String tenantCode, String assetCode) {
        requireTenant(scope, tenantCode);
        byte[] code;
        try { code = FixedAssetPersistenceRow.code(assetCode, "资产编码", false); }
        catch (IllegalArgumentException invalidCode) { throw invalid(); }
        FixedAssetPersistenceRow row = sql(scope, () -> mapper.selectByCode(scope, code));
        return row == null ? Optional.empty() : Optional.of(assetWithDimensions(scope, tenantCode, row));
    }

    @Override
    public void delete(AssetBusinessScope scope, String tenantCode, long assetId) {
        FixedAsset current = findById(scope, tenantCode, assetId).orElseThrow(JdbcFixedAssetRepository::invalid);
        int removed = sql(scope, () -> mapper.deleteDimensions(scope, assetId));
        if (removed != current.dimensionsOrEmpty().size()) throw invalid();
        List<FixedAssetDimensionPersistenceRow> remaining = sql(scope, () -> mapper.selectDimensions(scope, assetId));
        if (remaining == null || !remaining.isEmpty()) throw invalid();
        if (sql(scope, () -> mapper.delete(scope, assetId)) != 1) throw invalid();
    }

    @Override
    public List<String> dimensionConfig(AssetBusinessScope scope, String tenantCode) {
        requireTenant(scope, tenantCode);
        FixedAssetDimensionConfigRow row = sql(scope, () -> mapper.selectDimensionConfig(scope));
        if (row == null) return List.of("DEPARTMENT");
        try { return row.toDimensionCodes(); }
        catch (IllegalArgumentException invalidRow) { throw invalid(); }
    }

    @Override
    public List<String> saveDimensionConfig(AssetBusinessScope scope, String tenantCode, List<String> dimensionCodes) {
        requireTenant(scope, tenantCode);
        FixedAssetDimensionConfigRow row;
        try { row = FixedAssetDimensionConfigRow.fromDimensionCodes(dimensionCodes); }
        catch (IllegalArgumentException invalidRow) { throw invalid(); }
        FixedAssetDimensionConfigRow current = sql(scope, () -> mapper.selectDimensionConfig(scope));
        int affected = current == null ? sql(scope, () -> mapper.insertDimensionConfig(scope, row))
            : sql(scope, () -> mapper.updateDimensionConfig(scope, row));
        if (affected != 1) throw invalid();
        return row.toDimensionCodes();
    }

    @Override public long nextId() { throw invalid(); }
    @Override public FixedAsset save(FixedAsset asset) { throw invalid(); }
    @Override public List<FixedAsset> findByTenant(String tenantCode) { throw invalid(); }
    @Override public Optional<FixedAsset> findById(long assetId) { throw invalid(); }
    @Override public Optional<FixedAsset> findByTenantAndCode(String tenantCode, String assetCode) { throw invalid(); }
    @Override public void delete(long assetId) { throw invalid(); }
    @Override public List<String> dimensionConfig(String tenantCode) { throw invalid(); }
    @Override public List<String> saveDimensionConfig(String tenantCode, List<String> dimensionCodes) { throw invalid(); }

    private FixedAsset assetWithDimensions(AssetBusinessScope scope, String tenantCode, FixedAssetPersistenceRow row) {
        List<FixedAssetDimensionPersistenceRow> dimensions = sql(scope, () -> mapper.selectDimensions(scope, row.id()));
        if (dimensions == null || dimensions.stream().anyMatch(value -> value == null)) throw invalid();
        return asset(row, tenantCode, dimensions);
    }

    private static FixedAsset asset(FixedAssetPersistenceRow row, String tenantCode,
        List<FixedAssetDimensionPersistenceRow> dimensions) {
        Map<String, String> values = new LinkedHashMap<>();
        Map<String, FixedAssetDimensionBinding> bindings = new LinkedHashMap<>();
        try {
            for (FixedAssetDimensionPersistenceRow dimension : dimensions) {
                String code = dimension.dimensionCodeText();
                if (values.putIfAbsent(code, dimension.valueCodeText()) != null) throw invalid();
                var binding = dimension.binding();
                if (binding != null) bindings.put(code, binding);
            }
            return row.toAsset(tenantCode, values, bindings);
        } catch (IllegalArgumentException invalidRow) {
            throw invalid();
        }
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
        return new TenantLifecycleFenceException("固定资产存取未取得有效企业范围或完整固定事实");
    }
}
