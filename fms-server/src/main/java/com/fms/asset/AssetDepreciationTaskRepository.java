package com.fms.asset;

import java.util.List;
import java.util.Optional;

public interface AssetDepreciationTaskRepository {
    long nextId();
    AssetDepreciationTask save(AssetDepreciationTask task);
    AssetDepreciationAutoSetting saveSetting(AssetDepreciationAutoSetting setting);
    Optional<AssetDepreciationAutoSetting> findSetting(String tenantCode);
    Optional<AssetDepreciationTask> findByPeriod(String tenantCode, int year, int month);
    List<AssetDepreciationTask> findByTenant(String tenantCode);
    List<AssetDepreciationAutoSetting> findEnabledSettings();
}
