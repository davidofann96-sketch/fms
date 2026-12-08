package com.fms.tenant;

/**
 * Reports whether a tenant has persisted financial facts in one bounded data category.
 */
public interface TenantFinancialFactProbe {
    String category();

    boolean hasFinancialFacts(String tenantCode);

    default boolean hasFinancialFacts(TenantTableRouteService.TenantArchiveTableReadScope scope) {
        throw new TenantLifecycleFenceException("财务事实探针尚未接入固定表读取范围");
    }
}
