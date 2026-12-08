package com.fms.asset;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!test")
public class InMemoryAssetWorkloadRepository implements AssetWorkloadRepository {
    private final Map<String, AssetWorkload> records = new LinkedHashMap<>();

    @Override
    public synchronized AssetWorkload save(AssetWorkload workload) {
        records.put(key(workload.tenantCode(), workload.assetId(), workload.year(), workload.month()), workload);
        return workload;
    }

    @Override
    public synchronized Optional<AssetWorkload> find(String tenantCode, long assetId, int year, int month) {
        return Optional.ofNullable(records.get(key(tenantCode, assetId, year, month)));
    }

    @Override
    public synchronized List<AssetWorkload> findByTenant(String tenantCode) {
        return records.values().stream()
            .filter(item -> item != null && item.tenantCode().equals(tenantCode))
            .toList();
    }

    @Override
    public synchronized List<AssetWorkload> findByPeriod(String tenantCode, int year, int month) {
        return records.values().stream()
            .filter(item -> item.tenantCode().equals(tenantCode) && item.year() == year && item.month() == month)
            .toList();
    }

    @Override
    public synchronized BigDecimal sumExcept(String tenantCode, long assetId, int excludedYear, int excludedMonth) {
        return records.values().stream()
            .filter(item -> item.tenantCode().equals(tenantCode) && item.assetId() == assetId)
            .filter(item -> item.year() != excludedYear || item.month() != excludedMonth)
            .map(AssetWorkload::workload)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private String key(String tenantCode, long assetId, int year, int month) {
        return tenantCode + ':' + assetId + ':' + year + ':' + month;
    }
}
