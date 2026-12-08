package com.fms.report;

import com.fms.period.AccountingPeriodClosedEvent;
import com.fms.period.AccountingPeriodReverseClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
class FinancialReportPeriodEventListener {
    private final FinancialReportService reportService;

    FinancialReportPeriodEventListener(FinancialReportService reportService) {
        this.reportService = reportService;
    }

    @EventListener
    public void onPeriodClosed(AccountingPeriodClosedEvent event) {
        reportService.generateFormalReports(event.tenantCode(), event.year(), event.month());
    }

    @EventListener
    public void onPeriodReverseClosed(AccountingPeriodReverseClosedEvent event) {
        reportService.voidFormalReports(event.tenantCode(), event.year(), event.month(), event.reportArchive());
    }
}
