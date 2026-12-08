package com.fms.tenant;

import java.time.LocalDateTime;
import java.util.Map;

public record TenantResponse(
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
}
