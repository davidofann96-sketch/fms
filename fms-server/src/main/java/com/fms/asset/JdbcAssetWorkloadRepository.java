package com.fms.asset;

import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

/** 折旧工作量只从企业工作量表读取和保存。 */
@Repository
@Profile("test")
class JdbcAssetWorkloadRepository implements AssetWorkloadRepository {
    private final AssetWorkloadMapper mapper;

    JdbcAssetWorkloadRepository(AssetWorkloadMapper mapper) { this.mapper = mapper; }

    @Override
    public AssetWorkload save(AssetBusinessScope scope, AssetWorkload workload) {
        requireTenant(scope, workload == null ? null : workload.tenantCode());
        AssetWorkloadPersistenceRow row;
        try { row = AssetWorkloadPersistenceRow.from(workload); }
        catch (IllegalArgumentException invalidRow) { throw invalid(); }
        AssetWorkloadPersistenceRow current = sql(scope, () -> mapper.selectOne(scope, row.assetId(),
            row.accountingYear(), row.accountingMonth()));
        int affected = current == null ? sql(scope, () -> mapper.insert(scope, row))
            : sql(scope, () -> mapper.update(scope, row));
        if (affected != 1) throw invalid();
        return toWorkload(row, scope.getTenantCode());
    }

    @Override
    public List<AssetWorkload> findByTenant(AssetBusinessScope scope, String tenantCode) {
        requireTenant(scope, tenantCode);
        return convert(sql(scope, () -> mapper.selectAll(scope)), tenantCode);
    }

    @Override
    public Optional<AssetWorkload> find(AssetBusinessScope scope, String tenantCode, long assetId,
        int year, int month) {
        requireTenant(scope, tenantCode);
        return Optional.ofNullable(sql(scope, () -> mapper.selectOne(scope, assetId, year, month)))
            .map(row -> toWorkload(row, tenantCode));
    }

    @Override
    public List<AssetWorkload> findByPeriod(AssetBusinessScope scope, String tenantCode, int year, int month) {
        requireTenant(scope, tenantCode);
        return convert(sql(scope, () -> mapper.selectByPeriod(scope, year, month)), tenantCode);
    }

    @Override
    public BigDecimal sumExcept(AssetBusinessScope scope, String tenantCode, long assetId,
        int excludedYear, int excludedMonth) {
        requireTenant(scope, tenantCode);
        BigDecimal sum = sql(scope, () -> mapper.sumExcept(scope, assetId, excludedYear, excludedMonth));
        if (sum == null) throw invalid();
        return sum;
    }

    @Override public AssetWorkload save(AssetWorkload workload) { throw invalid(); }
    @Override public List<AssetWorkload> findByTenant(String tenantCode) { throw invalid(); }
    @Override public Optional<AssetWorkload> find(String tenantCode, long assetId, int year, int month) { throw invalid(); }
    @Override public List<AssetWorkload> findByPeriod(String tenantCode, int year, int month) { throw invalid(); }
    @Override public BigDecimal sumExcept(String tenantCode, long assetId, int excludedYear, int excludedMonth) { throw invalid(); }

    private static List<AssetWorkload> convert(List<AssetWorkloadPersistenceRow> rows, String tenantCode) {
        if (rows == null || rows.stream().anyMatch(row -> row == null)) throw invalid();
        return rows.stream().map(row -> toWorkload(row, tenantCode)).toList();
    }

    private static AssetWorkload toWorkload(AssetWorkloadPersistenceRow row, String tenantCode) {
        try { return row.toWorkload(tenantCode); }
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
        return new TenantLifecycleFenceException("资产工作量存取未取得有效企业范围或完整工作量事实");
    }
}
