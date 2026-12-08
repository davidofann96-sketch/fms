package com.fms.external;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("external-in-memory")
class InMemoryExternalUnknownCodePolicyRepository implements ExternalUnknownCodePolicyRepository {
    private final AtomicLong ids = new AtomicLong();
    private final ConcurrentHashMap<Long, ExternalUnknownCodePolicy> policies = new ConcurrentHashMap<>();
    public long nextId() { return ids.incrementAndGet(); }
    public ExternalUnknownCodePolicy save(ExternalUnknownCodePolicy policy) { policies.put(policy.policyId(), policy); ids.accumulateAndGet(policy.policyId(), Math::max); return policy; }
    public List<ExternalUnknownCodePolicy> findByTenant(String tenantCode) { return policies.values().stream().filter(item -> item.tenantCode().equals(tenantCode)).toList(); }
    public Optional<ExternalUnknownCodePolicy> findByTenantAndDimension(String tenantCode, String dimensionType) { return findByTenant(tenantCode).stream().filter(item -> item.dimensionType().equals(dimensionType)).findFirst(); }
}
