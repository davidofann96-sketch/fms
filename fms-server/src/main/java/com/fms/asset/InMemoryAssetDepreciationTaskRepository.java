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
public class InMemoryAssetDepreciationTaskRepository implements AssetDepreciationTaskRepository {
    private final Map<Long, AssetDepreciationTask> tasks = new LinkedHashMap<>();
    private final Map<String, AssetDepreciationAutoSetting> settings = new LinkedHashMap<>();
    private long sequence;

    public synchronized long nextId() { return ++sequence; }
    public synchronized AssetDepreciationTask save(AssetDepreciationTask task) {
        sequence = Math.max(sequence, task.taskId()); tasks.put(task.taskId(), task); return task;
    }
    public synchronized AssetDepreciationAutoSetting saveSetting(AssetDepreciationAutoSetting setting) {
        settings.put(setting.tenantCode(), setting); return setting;
    }
    public synchronized Optional<AssetDepreciationAutoSetting> findSetting(String tenantCode) {
        return Optional.ofNullable(settings.get(tenantCode));
    }
    public synchronized Optional<AssetDepreciationTask> findByPeriod(String tenantCode, int year, int month) {
        return tasks.values().stream().filter(task -> task.tenantCode().equals(tenantCode))
            .filter(task -> task.year() == year && task.month() == month).findFirst();
    }
    public synchronized List<AssetDepreciationTask> findByTenant(String tenantCode) {
        return new ArrayList<>(tasks.values().stream().filter(task -> task.tenantCode().equals(tenantCode)).toList());
    }
    public synchronized List<AssetDepreciationAutoSetting> findEnabledSettings() {
        return settings.values().stream().filter(AssetDepreciationAutoSetting::enabled).toList();
    }
}
