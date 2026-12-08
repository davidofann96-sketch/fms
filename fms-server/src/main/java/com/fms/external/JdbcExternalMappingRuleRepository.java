package com.fms.external;

import com.fms.persistence.JdbcJsonStateStore;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!external-in-memory")
class JdbcExternalMappingRuleRepository extends InMemoryExternalMappingRuleRepository {
    private static final String NAMESPACE = "external-mapping-rule";
    private final JdbcJsonStateStore store;

    JdbcExternalMappingRuleRepository(JdbcJsonStateStore store) {
        this.store = store;
        // 启动恢复只填充父类序列/缓存；禁止再次写入已有持久化行。
        store.loadAll(NAMESPACE, ExternalMappingRule.class).forEach(super::save);
    }

    @Override
    public synchronized ExternalMappingRule save(ExternalMappingRule rule) {
        ExternalMappingRule saved = super.save(rule);
        store.save(NAMESPACE, Long.toString(saved.ruleId()), saved);
        return saved;
    }

    @Override
    public synchronized void delete(long ruleId) {
        super.delete(ruleId);
        store.delete(NAMESPACE, Long.toString(ruleId));
    }

    @Override
    public synchronized Optional<ExternalMappingRule> findById(long ruleId) {
        return store.loadByKey(NAMESPACE, Long.toString(ruleId), ExternalMappingRule.class);
    }

    @Override
    public synchronized List<ExternalMappingRule> findByTenant(String tenantCode) {
        return store.loadByTenant(NAMESPACE, tenantCode, ExternalMappingRule.class);
    }
}
