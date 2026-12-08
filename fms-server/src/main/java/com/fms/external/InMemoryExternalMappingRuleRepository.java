package com.fms.external;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("external-in-memory")
class InMemoryExternalMappingRuleRepository implements ExternalMappingRuleRepository {
    private final AtomicLong ids = new AtomicLong();
    private final ConcurrentHashMap<Long, ExternalMappingRule> rules = new ConcurrentHashMap<>();

    public long nextId() { return ids.incrementAndGet(); }
    public ExternalMappingRule save(ExternalMappingRule rule) {
        rules.put(rule.ruleId(), rule);
        ids.accumulateAndGet(rule.ruleId(), Math::max);
        return rule;
    }
    public void delete(long ruleId) { rules.remove(ruleId); }
    public Optional<ExternalMappingRule> findById(long ruleId) { return Optional.ofNullable(rules.get(ruleId)); }
    public List<ExternalMappingRule> findByTenant(String tenantCode) {
        return rules.values().stream().filter(rule -> rule.tenantCode().equals(tenantCode)).toList();
    }
}
