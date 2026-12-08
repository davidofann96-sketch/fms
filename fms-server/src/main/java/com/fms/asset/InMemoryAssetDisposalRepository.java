package com.fms.asset;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!test")
public class InMemoryAssetDisposalRepository implements AssetDisposalRepository {
    private final Map<Long, AssetDisposalRecord> records = new LinkedHashMap<>();
    private long sequence;

    @Override
    public synchronized long nextId() {
        return ++sequence;
    }

    @Override
    public synchronized AssetDisposalRecord save(AssetDisposalRecord record) {
        sequence = Math.max(sequence, record.disposalId());
        records.put(record.disposalId(), record);
        return record;
    }

    @Override
    public synchronized Optional<AssetDisposalRecord> findById(String tenantCode, long disposalId) {
        return Optional.ofNullable(records.get(disposalId)).filter(record -> record.tenantCode().equals(tenantCode));
    }

    @Override
    public synchronized Optional<AssetDisposalRecord> findByAssetId(String tenantCode, long assetId) {
        return records.values().stream()
            .filter(record -> record.tenantCode().equals(tenantCode) && record.assetId() == assetId)
            .findFirst();
    }

    @Override
    public synchronized List<AssetDisposalRecord> findByTenant(String tenantCode) {
        return records.values().stream().filter(record -> record.tenantCode().equals(tenantCode)).toList();
    }
}
