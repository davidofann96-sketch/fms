package com.fms.period;

import com.fms.tenant.TenantTableRouteService.NoticePublishIntent;

public record AccountingPeriodClosedEvent(
    String tenantCode,
    int year,
    int month,
    NoticePublishIntent sourceIntent,
    boolean agedAssetNoticeHandledByCommand
) {
    public AccountingPeriodClosedEvent(String tenantCode, int year, int month, NoticePublishIntent sourceIntent) {
        this(tenantCode, year, month, sourceIntent, false);
    }

    public AccountingPeriodClosedEvent(String tenantCode, int year, int month) {
        this(tenantCode, year, month, null);
    }
}
