package com.fms.period;

import com.fms.tenant.TenantTableRouteService.NoticePublishIntent;

public record AccountingPeriodCloseFailedEvent(
    String tenantCode,
    int year,
    int month,
    String reason,
    NoticePublishIntent sourceIntent
) {
    public AccountingPeriodCloseFailedEvent(String tenantCode, int year, int month, String reason) {
        this(tenantCode, year, month, reason, null);
    }
}
