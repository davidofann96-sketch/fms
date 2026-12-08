package com.fms.period;

import com.fms.report.FinancialReportService.PeriodVoidArchivePlan;

public record AccountingPeriodReverseClosedEvent(
    String tenantCode,
    int year,
    int month,
    PeriodVoidArchivePlan reportArchive
) {
    public AccountingPeriodReverseClosedEvent(String tenantCode, int year, int month) {
        this(tenantCode, year, month, null);
    }
}
