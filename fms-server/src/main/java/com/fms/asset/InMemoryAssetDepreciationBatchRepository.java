package com.fms.asset;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!test")
public class InMemoryAssetDepreciationBatchRepository implements AssetDepreciationBatchRepository {
    private final Map<Long, AssetDepreciationBatch> batches = new LinkedHashMap<>();
    private long sequence;

    @Override
    public synchronized long nextId() {
        return ++sequence;
    }

    @Override
    public synchronized AssetDepreciationBatch save(AssetDepreciationBatch batch) {
        sequence = Math.max(sequence, batch.batchId());
        batches.put(batch.batchId(), batch);
        return batch;
    }

    @Override
    public synchronized Optional<AssetDepreciationBatch> findByPeriod(String tenantCode, int year, int month) {
        return batches.values().stream()
            .filter(batch -> batch.tenantCode().equals(tenantCode))
            .filter(batch -> batch.year() == year && batch.month() == month)
            .filter(batch -> !"CANCELLED".equals(batch.status()))
            .findFirst();
    }

    @Override
    public synchronized Optional<AssetDepreciationBatch> findById(String tenantCode, long batchId) {
        return Optional.ofNullable(batches.get(batchId))
            .filter(batch -> batch.tenantCode().equals(tenantCode));
    }

    @Override
    public synchronized List<AssetDepreciationBatch> findByTenant(String tenantCode) {
        return new ArrayList<>(batches.values().stream()
            .filter(batch -> batch.tenantCode().equals(tenantCode))
            .toList());
    }
}
