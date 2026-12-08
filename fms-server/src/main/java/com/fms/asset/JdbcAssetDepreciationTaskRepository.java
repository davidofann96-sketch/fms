package com.fms.asset;

import com.fms.persistence.JdbcJsonStateStore;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("test")
class JdbcAssetDepreciationTaskRepository extends InMemoryAssetDepreciationTaskRepository {
    private static final String TASK_NS = "asset-depreciation-task";
    private static final String SETTING_NS = "asset-depreciation-setting";
    private final JdbcJsonStateStore store;

    JdbcAssetDepreciationTaskRepository(JdbcJsonStateStore store) {
        this.store = store;
    }

    @Override public synchronized AssetDepreciationTask save(AssetDepreciationTask task) {
        AssetDepreciationTask saved = super.save(task);
        store.save(TASK_NS, Long.toString(saved.taskId()), saved);
        return saved;
    }

    @Override public synchronized AssetDepreciationAutoSetting saveSetting(AssetDepreciationAutoSetting setting) {
        AssetDepreciationAutoSetting saved = super.saveSetting(setting);
        store.save(SETTING_NS, saved.tenantCode(), saved);
        return saved;
    }
}
