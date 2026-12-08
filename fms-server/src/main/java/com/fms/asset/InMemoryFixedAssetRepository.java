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
public class InMemoryFixedAssetRepository implements FixedAssetRepository {
    private final Map<Long, FixedAsset> assets = new LinkedHashMap<>();
    private final Map<String, List<String>> dimensionConfigs = new LinkedHashMap<>();
    private long sequence;

    @Override
    public synchronized long nextId() {
        return ++sequence;
    }

    @Override
    public synchronized FixedAsset save(FixedAsset asset) {
        sequence = Math.max(sequence, asset.assetId());
        assets.put(asset.assetId(), asset);
        return asset;
    }

    @Override
    public synchronized List<FixedAsset> findByTenant(String tenantCode) {
        return assets.values().stream().filter(asset -> asset.tenantCode().equals(tenantCode)).toList();
    }

    @Override
    public synchronized Optional<FixedAsset> findById(long assetId) {
        return Optional.ofNullable(assets.get(assetId));
    }

    @Override
    public synchronized Optional<FixedAsset> findByTenantAndCode(String tenantCode, String assetCode) {
        return assets.values().stream()
            .filter(asset -> asset.tenantCode().equals(tenantCode) && asset.assetCode().equals(assetCode))
            .findFirst();
    }

    @Override
    public synchronized void delete(long assetId) {
        assets.remove(assetId);
    }

    @Override
    public synchronized List<String> dimensionConfig(String tenantCode) {
        return dimensionConfigs.computeIfAbsent(tenantCode, ignored -> new ArrayList<>(List.of("DEPARTMENT")));
    }

    @Override
    public synchronized List<String> saveDimensionConfig(String tenantCode, List<String> dimensionCodes) {
        List<String> saved = new ArrayList<>(dimensionCodes);
        dimensionConfigs.put(tenantCode, saved);
        return List.copyOf(saved);
    }
}
