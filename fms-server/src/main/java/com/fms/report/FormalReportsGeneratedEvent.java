package com.fms.report;

import com.fms.tenant.TenantTableRouteService.NoticePublishIntent;

public record FormalReportsGeneratedEvent(
    String tenantCode,
    int year,
    int month,
    NoticePublishIntent sourceIntent
) {
    public FormalReportsGeneratedEvent(String tenantCode, int year, int month) {
        this(tenantCode, year, month, null);
    }
}
