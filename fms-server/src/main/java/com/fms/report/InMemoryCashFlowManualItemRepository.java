package com.fms.report;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!test")
class InMemoryCashFlowManualItemRepository implements CashFlowManualItemRepository {
    private final Map<String, Map<String, BigDecimal>> data = new HashMap<>();
    private final Set<String> tenantsWithItems = new HashSet<>();

    @Override
    public synchronized Map<String, BigDecimal> findByPeriod(String tenantCode, int year, int month) {
        return new HashMap<>(data.getOrDefault(key(tenantCode, year, month), Map.of()));
    }

    @Override
    public synchronized BigDecimal save(String tenantCode, int year, int month, String itemKey, BigDecimal amount, String remark) {
        Map<String, BigDecimal> items = data.computeIfAbsent(key(tenantCode, year, month), ignored -> new HashMap<>());
        BigDecimal before = items.getOrDefault(itemKey, BigDecimal.ZERO);
        items.put(itemKey, amount);
        tenantsWithItems.add(tenantCode);
        return before;
    }

    @Override
    public synchronized boolean existsByTenant(String tenantCode) {
        return tenantsWithItems.contains(tenantCode);
    }

    private String key(String tenantCode, int year, int month) {
        return tenantCode + "-" + year + "-" + month;
    }
}
