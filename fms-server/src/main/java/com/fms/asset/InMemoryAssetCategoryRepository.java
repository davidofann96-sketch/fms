package com.fms.asset;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!test")
public class InMemoryAssetCategoryRepository implements AssetCategoryRepository {
    private final Map<String, AssetCategory> categories = new LinkedHashMap<>();
    private long sequence;

    @Override
    public synchronized long nextId() {
        return ++sequence;
    }

    @Override
    public synchronized AssetCategory save(AssetCategory category) {
        sequence = Math.max(sequence, category.categoryId());
        categories.put(key(category.tenantCode(), category.categoryCode()), category);
        return category;
    }

    @Override
    public synchronized List<AssetCategory> findByTenant(String tenantCode) {
        return categories.values().stream()
            .filter(category -> category.tenantCode().equals(tenantCode))
            .toList();
    }

    @Override
    public synchronized AssetCategory replace(AssetBusinessScope scope, AssetCategory current, AssetCategory changed) {
        if (scope != null) return AssetCategoryRepository.super.replace(scope, current, changed);
        String oldKey = key(current.tenantCode(), current.categoryCode());
        String newKey = key(changed.tenantCode(), changed.categoryCode());
        if (!current.equals(categories.get(oldKey)) || current.categoryId() != changed.categoryId()
            || !current.tenantCode().equals(changed.tenantCode())
            || !oldKey.equals(newKey) && categories.containsKey(newKey)) {
            throw new TenantLifecycleFenceException("资产分类原身份或目标编码变化");
        }
        categories.remove(oldKey);
        return save(changed);
    }

    @Override
    public synchronized Optional<AssetCategory> findByTenantAndCode(String tenantCode, String categoryCode) {
        return Optional.ofNullable(categories.get(key(tenantCode, categoryCode)));
    }

    @Override
    public synchronized void delete(String tenantCode, String categoryCode) {
        categories.remove(key(tenantCode, categoryCode));
    }

    @Override
    public synchronized boolean isReferenced(String tenantCode, String categoryCode) {
        return false;
    }

    @Override
    public synchronized void markReferenced(String tenantCode, String categoryCode) {
        // 分类服务使用实际资产卡片检查引用，内存替身也不保存重复标记。
    }

    private String key(String tenantCode, String categoryCode) {
        return tenantCode + "::" + categoryCode;
    }
}
