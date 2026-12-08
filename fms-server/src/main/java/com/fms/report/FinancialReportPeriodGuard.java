package com.fms.report;

import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;

public interface FinancialReportPeriodGuard {
    void ensureReverseCloseAllowed(PeriodBusinessScope scope, int year, int month);

    default void ensureReverseCloseAllowed(String tenantCode, int year, int month) {
        throw new UnsupportedOperationException("反结账锁定报表检查必须使用固定表作用域");
    }
}
