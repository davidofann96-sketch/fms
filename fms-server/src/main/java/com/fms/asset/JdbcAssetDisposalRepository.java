package com.fms.asset;

import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

/** 资产处置历史只从企业处置表读取和保存。 */
@Repository
@Profile("test")
class JdbcAssetDisposalRepository implements AssetDisposalRepository {
    private final AssetDisposalMapper mapper;

    JdbcAssetDisposalRepository(AssetDisposalMapper mapper) { this.mapper = mapper; }

    @Override
    public long nextId(AssetBusinessScope scope) {
        requireTenant(scope, scope == null ? null : scope.getTenantCode());
        Long id = sql(scope, () -> mapper.nextId(scope));
        if (id == null || id < 1) throw invalid();
        return id;
    }

    @Override
    public AssetDisposalRecord save(AssetBusinessScope scope, AssetDisposalRecord record) {
        requireTenant(scope, record == null ? null : record.tenantCode());
        AssetDisposalPersistenceRow row;
        try { row = AssetDisposalPersistenceRow.from(record); }
        catch (IllegalArgumentException invalidRow) { throw invalid(); }
        if (sql(scope, () -> mapper.insert(scope, row)) != 1) throw invalid();
        return toRecord(row, scope.getTenantCode());
    }

    @Override
    public Optional<AssetDisposalRecord> findById(AssetBusinessScope scope, String tenantCode, long disposalId) {
        requireTenant(scope, tenantCode);
        return Optional.ofNullable(sql(scope, () -> mapper.selectById(scope, disposalId)))
            .map(row -> toRecord(row, tenantCode));
    }

    @Override
    public Optional<AssetDisposalRecord> findByAssetId(AssetBusinessScope scope, String tenantCode, long assetId) {
        requireTenant(scope, tenantCode);
        return Optional.ofNullable(sql(scope, () -> mapper.selectByAssetId(scope, assetId)))
            .map(row -> toRecord(row, tenantCode));
    }

    @Override
    public List<AssetDisposalRecord> findByTenant(AssetBusinessScope scope, String tenantCode) {
        requireTenant(scope, tenantCode);
        List<AssetDisposalPersistenceRow> rows = sql(scope, () -> mapper.selectAll(scope));
        if (rows == null || rows.stream().anyMatch(row -> row == null)) throw invalid();
        return rows.stream().map(row -> toRecord(row, tenantCode)).toList();
    }

    @Override public long nextId() { throw invalid(); }
    @Override public AssetDisposalRecord save(AssetDisposalRecord record) { throw invalid(); }
    @Override public Optional<AssetDisposalRecord> findById(String tenantCode, long disposalId) { throw invalid(); }
    @Override public Optional<AssetDisposalRecord> findByAssetId(String tenantCode, long assetId) { throw invalid(); }
    @Override public List<AssetDisposalRecord> findByTenant(String tenantCode) { throw invalid(); }

    private static AssetDisposalRecord toRecord(AssetDisposalPersistenceRow row, String tenantCode) {
        try { return row.toRecord(tenantCode); }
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
        return new TenantLifecycleFenceException("资产处置存取未取得有效企业范围或完整处置事实");
    }
}
