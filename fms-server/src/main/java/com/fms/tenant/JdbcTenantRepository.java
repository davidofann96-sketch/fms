package com.fms.tenant;

import com.fms.persistence.JdbcJsonStateStore;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("test")
class JdbcTenantRepository implements TenantRepository {
    private static final String NS = "tenant";
    private final JdbcJsonStateStore store;

    JdbcTenantRepository(JdbcJsonStateStore store) {
        this.store = store;
    }

    @Override
    public TenantRecord save(TenantRecord tenant) {
        store.save(NS, tenant.tenantCode(), tenant);
        return tenant;
    }

    @Override
    public void clear() {
        store.clear(NS);
    }

    @Override
    public void delete(String tenantCode) {
        store.delete(NS, tenantCode);
    }

    @Override
    public boolean existsByCode(String tenantCode) {
        return findByCode(tenantCode).isPresent();
    }

    @Override
    public Optional<TenantRecord> findByCode(String tenantCode) {
        return loadAll().stream()
            .filter(tenant -> tenantCode.equals(tenant.tenantCode()))
            .findFirst();
    }

    @Override
    public Optional<TenantStatus> findStatusByCode(String tenantCode) {
        return findByCode(tenantCode).map(TenantRecord::status);
    }

    @Override
    public List<TenantRecord> findAll() {
        return loadAll();
    }

    private List<TenantRecord> loadAll() {
        return store.loadAll(NS, TenantRecord.class).stream()
            .sorted(Comparator.comparing(TenantRecord::createTime,
                Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(TenantRecord::tenantCode,
                    Comparator.nullsFirst(Comparator.naturalOrder())))
            .toList();
    }
}
