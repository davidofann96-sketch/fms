package com.fms.external;

import com.fms.persistence.JdbcJsonStateStore;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!external-in-memory")
class JdbcExternalUnknownCodePolicyRepository extends InMemoryExternalUnknownCodePolicyRepository {
    private static final String NAMESPACE = "external-unknown-code-policy";
    private final JdbcJsonStateStore store;
    JdbcExternalUnknownCodePolicyRepository(JdbcJsonStateStore store) { this.store = store; store.loadAll(NAMESPACE, ExternalUnknownCodePolicy.class).forEach(super::save); }
    @Override public synchronized ExternalUnknownCodePolicy save(ExternalUnknownCodePolicy policy) { ExternalUnknownCodePolicy saved = super.save(policy); store.save(NAMESPACE, Long.toString(saved.policyId()), saved); return saved; }
    @Override public synchronized List<ExternalUnknownCodePolicy> findByTenant(String tenantCode) { return store.loadByTenant(NAMESPACE, tenantCode, ExternalUnknownCodePolicy.class); }
    @Override public synchronized Optional<ExternalUnknownCodePolicy> findByTenantAndDimension(String tenantCode, String dimensionType) {
        java.util.LinkedHashMap<String, Object> fields = new java.util.LinkedHashMap<>();
        fields.put("tenantCode", tenantCode);
        fields.put("dimensionType", dimensionType);
        return store.loadByJsonFields(NAMESPACE, fields, ExternalUnknownCodePolicy.class).stream().findFirst();
    }
}
