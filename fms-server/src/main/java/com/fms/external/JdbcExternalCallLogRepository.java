package com.fms.external;

import com.fms.persistence.JdbcJsonStateStore;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!external-in-memory")
class JdbcExternalCallLogRepository extends InMemoryExternalCallLogRepository {
    private static final String NAMESPACE = "external-call-log";
    private final JdbcJsonStateStore store;

    JdbcExternalCallLogRepository(JdbcJsonStateStore store) {
        this.store = store;
        // 启动恢复只填充父类序列/缓存；禁止再次写入已有持久化行。
        store.loadAll(NAMESPACE, ExternalCallLog.class).forEach(super::save);
    }

    @Override
    public synchronized ExternalCallLog save(ExternalCallLog log) {
        ExternalCallLog saved = super.save(log);
        store.save(NAMESPACE, Long.toString(saved.logId()), saved);
        return saved;
    }

    @Override
    public synchronized List<ExternalCallLog> findByTenant(String tenantCode) {
        return store.loadByTenant(NAMESPACE, tenantCode, ExternalCallLog.class);
    }
}
