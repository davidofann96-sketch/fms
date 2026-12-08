package com.fms.employee;

import com.fms.persistence.JdbcJsonStateStore;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("test")
class JdbcEmployeeRepository extends InMemoryEmployeeRepository {
    private static final String NAMESPACE = "employee";
    private final JdbcJsonStateStore store;

    JdbcEmployeeRepository(JdbcJsonStateStore store) {
        this.store = store;
        store.loadAll(NAMESPACE, EmployeeRecord.class).forEach(super::save);
    }

    @Override
    public synchronized EmployeeRecord save(EmployeeRecord employee) {
        EmployeeRecord saved = super.save(employee);
        store.save(NAMESPACE, saved.tenantCode() + "::" + saved.employeeId(), saved);
        return saved;
    }

    /** test 环境以同一事务提交后的数据库事实为准，避免回滚后读取到内存残留。 */
    @Override
    public synchronized Optional<EmployeeRecord> findById(String tenantCode, long employeeId) {
        return loadAll().stream()
            .filter(employee -> tenantCode.equals(employee.tenantCode()))
            .filter(employee -> employee.employeeId() == employeeId)
            .findFirst();
    }

    @Override
    public synchronized Optional<EmployeeRecord> findByWxUserId(String tenantCode, String wxUserId) {
        if (wxUserId == null || wxUserId.isBlank()) {
            return Optional.empty();
        }
        String normalized = wxUserId.trim();
        return loadAll().stream()
            .filter(employee -> tenantCode.equals(employee.tenantCode()))
            .filter(employee -> normalized.equals(employee.wxUserId()))
            .findFirst();
    }

    @Override
    public synchronized List<EmployeeRecord> findByTenant(String tenantCode) {
        return loadAll().stream()
            .filter(employee -> tenantCode.equals(employee.tenantCode()))
            .sorted(java.util.Comparator.comparingLong(EmployeeRecord::employeeId))
            .toList();
    }

    @Override
    public synchronized void clear() {
        super.clear();
        store.clear(NAMESPACE);
    }

    private List<EmployeeRecord> loadAll() {
        return store.loadAll(NAMESPACE, EmployeeRecord.class);
    }
}
