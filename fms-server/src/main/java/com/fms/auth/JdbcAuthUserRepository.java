package com.fms.auth;

import com.fms.persistence.JdbcJsonStateStore;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("test")
class JdbcAuthUserRepository extends InMemoryAuthUserRepository {
    private static final String NS = "auth-user";
    private final JdbcJsonStateStore store;

    JdbcAuthUserRepository(JdbcJsonStateStore store) {
        this.store = store;
        store.loadAll(NS, AuthUser.class).forEach(super::save);
    }

    @Override
    public synchronized AuthUser save(AuthUser user) {
        store.save(NS, Long.toString(user.userId()), user);
        return super.save(user);
    }

    @Override
    public synchronized void delete(long userId) {
        store.delete(NS, Long.toString(userId));
        super.delete(userId);
    }

    @Override
    public synchronized void clear() {
        store.clear(NS);
        super.clear();
    }

    /** test 环境读取以数据库为准，避免事务回滚后同进程缓存残留成员关系。 */
    @Override
    public synchronized Optional<AuthUser> findByUsername(String username) {
        return loadAll().stream().filter(user -> user.username().equals(username)).findFirst();
    }

    @Override
    public synchronized Optional<AuthUser> findById(long userId) {
        return loadAll().stream().filter(user -> user.userId() == userId).findFirst();
    }

    @Override
    public synchronized List<AuthUser> findAll() {
        return loadAll();
    }

    @Override
    public synchronized List<AuthUser> findByTenant(String tenantCode) {
        return loadAll().stream()
            .filter(user -> user.tenantCodes() != null && user.tenantCodes().contains(tenantCode))
            .filter(user -> !user.deleted())
            .sorted((left, right) -> Long.compare(left.userId(), right.userId()))
            .toList();
    }

    private List<AuthUser> loadAll() {
        return store.loadAll(NS, AuthUser.class);
    }
}
