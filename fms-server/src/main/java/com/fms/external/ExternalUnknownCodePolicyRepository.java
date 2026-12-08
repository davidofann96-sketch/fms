package com.fms.external;

import java.util.List;
import java.util.Optional;

interface ExternalUnknownCodePolicyRepository {
    long nextId();
    ExternalUnknownCodePolicy save(ExternalUnknownCodePolicy policy);
    List<ExternalUnknownCodePolicy> findByTenant(String tenantCode);
    Optional<ExternalUnknownCodePolicy> findByTenantAndDimension(String tenantCode, String dimensionType);
}
