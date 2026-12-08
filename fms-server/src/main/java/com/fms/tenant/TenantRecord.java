package com.fms.tenant;

import java.time.LocalDateTime;
import java.util.Map;

record TenantRecord(
    String tenantCode,
    String tenantName,
    String shortName,
    AccountingStandard accountingStandard,
    CarryForwardMethod carryForwardMethod,
    TenantStatus status,
    Map<String, Object> config,
    TenantInitializationResult initialization,
    LocalDateTime createTime,
    LocalDateTime updateTime
) {
    TenantResponse toResponse() {
        Map<String, Object> visibleConfig = new java.util.LinkedHashMap<>(config);
        visibleConfig.remove(TenantWecomModuleGeneration.KEY);
        visibleConfig.remove(TenantThemeAppearance.CONFIG_KEY);
        visibleConfig.remove(TenantThemeService.OPERATIONS_KEY);
        return new TenantResponse(
            tenantCode,
            tenantName,
            shortName,
            accountingStandard,
            carryForwardMethod,
            status,
            visibleConfig,
            initialization,
            createTime,
            updateTime
        );
    }
}
