package com.fms.asset;

import java.util.List;
import java.util.Optional;

public interface AssetDepreciationBatchRepository {
    long nextId();

    AssetDepreciationBatch save(AssetDepreciationBatch batch);

    Optional<AssetDepreciationBatch> findByPeriod(String tenantCode, int year, int month);

    Optional<AssetDepreciationBatch> findById(String tenantCode, long batchId);

    List<AssetDepreciationBatch> findByTenant(String tenantCode);
}
