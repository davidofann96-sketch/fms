package com.fms.asset;

import com.fms.persistence.JdbcJsonStateStore;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("test")
class JdbcAssetDepreciationBatchRepository extends InMemoryAssetDepreciationBatchRepository {
    private static final String NS = "asset-depreciation-batch";
    private final JdbcJsonStateStore store;

    JdbcAssetDepreciationBatchRepository(JdbcJsonStateStore store) {
        this.store = store;
    }

    @Override
    public synchronized AssetDepreciationBatch save(AssetDepreciationBatch batch) {
        AssetDepreciationBatch saved = super.save(batch);
        store.save(NS, Long.toString(batch.batchId()), saved);
        return saved;
    }

    /** test profile 下查询以 JDBC 为准，避免事务回滚后父类缓存残留。 */
    @Override
    public synchronized Optional<AssetDepreciationBatch> findByPeriod(String tenantCode, int year, int month) {
        return store.loadByTenant(NS, tenantCode, AssetDepreciationBatch.class).stream()
            .filter(batch -> batch.year() == year && batch.month() == month)
            .filter(batch -> !"CANCELLED".equals(batch.status()))
            .findFirst();
    }

    @Override
    public synchronized Optional<AssetDepreciationBatch> findById(String tenantCode, long batchId) {
        return store.loadByKey(NS, Long.toString(batchId), AssetDepreciationBatch.class)
            .filter(batch -> tenantCode.equals(batch.tenantCode()));
    }

    @Override
    public synchronized List<AssetDepreciationBatch> findByTenant(String tenantCode) {
        return store.loadByTenant(NS, tenantCode, AssetDepreciationBatch.class);
    }

}
