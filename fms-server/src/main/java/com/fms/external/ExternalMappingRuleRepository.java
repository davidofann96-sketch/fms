package com.fms.external;

import java.util.List;
import java.util.Optional;

interface ExternalMappingRuleRepository {
    long nextId();
    ExternalMappingRule save(ExternalMappingRule rule);
    void delete(long ruleId);
    Optional<ExternalMappingRule> findById(long ruleId);
    List<ExternalMappingRule> findByTenant(String tenantCode);
}
