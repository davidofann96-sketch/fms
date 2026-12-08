package com.fms.role;

import com.fms.persistence.JdbcJsonStateStore;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("test")
class JdbcRoleRepository extends InMemoryRoleRepository {
    private static final String NS = "role";
    private final JdbcJsonStateStore store;

    JdbcRoleRepository(JdbcJsonStateStore store) {
        this.store = store;
    }

    @Override
    public synchronized RoleRecord save(RoleRecord role) {
        RoleRecord saved = super.save(role);
        store.save(NS, Long.toString(role.roleId()), saved);
        return saved;
    }

    @Override
    public synchronized void delete(long roleId) {
        super.delete(roleId);
        store.delete(NS, Long.toString(roleId));
    }

    @Override
    public synchronized void clear() {
        super.clear();
        store.clear(NS);
    }

    /** test 环境以数据库为权威读取源，避免事务回滚后同进程缓存残留角色状态。 */
    @Override
    public synchronized Optional<RoleRecord> findByTenantAndCode(String tenantCode, String roleCode) {
        return loadAll().stream()
            .filter(role -> tenantCode.equals(role.tenantCode()) && roleCode.equals(role.roleCode()))
            .findFirst();
    }

    @Override
    public synchronized Optional<RoleRecord> findById(long roleId) {
        return loadAll().stream().filter(role -> role.roleId() == roleId).findFirst();
    }

    @Override
    public synchronized List<RoleRecord> findByTenant(String tenantCode) {
        return loadAll().stream()
            .filter(role -> tenantCode.equals(role.tenantCode()))
            .sorted((left, right) -> Long.compare(left.roleId(), right.roleId()))
            .toList();
    }

    private List<RoleRecord> loadAll() {
        return store.loadAll(NS, RoleRecord.class);
    }
}
