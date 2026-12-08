package com.fms.tenant;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!test")
public class InMemoryTenantRepository implements TenantRepository {
    private final ConcurrentHashMap<String, TenantRecord> tenants = new ConcurrentHashMap<>();

    @Override
    public boolean existsByCode(String tenantCode) {
        return tenants.containsKey(tenantCode);
    }

    @Override
    public TenantRecord save(TenantRecord tenant) {
        tenants.put(tenant.tenantCode(), tenant);
        return tenant;
    }

    @Override
    public Optional<TenantRecord> findByCode(String tenantCode) {
        return Optional.ofNullable(tenants.get(tenantCode));
    }

    @Override
    public Optional<TenantStatus> findStatusByCode(String tenantCode) {
        return findByCode(tenantCode).map(TenantRecord::status);
    }

    @Override
    public List<TenantRecord> findAll() {
        return tenants.values().stream()
            .sorted(Comparator.comparing(TenantRecord::createTime))
            .toList();
    }

    @Override
    public void delete(String tenantCode) {
        tenants.remove(tenantCode);
    }

    @Override
    public void clear() {
        tenants.clear();
    }
}
