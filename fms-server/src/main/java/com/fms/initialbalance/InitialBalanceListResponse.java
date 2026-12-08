package com.fms.initialbalance;

import java.util.List;
import com.fms.period.AccountingPeriodService.InitialBalanceBookkeeping;

public record InitialBalanceListResponse(
    String tenantCode,
    int year,
    String enabledPeriodCode,
    boolean sealed,
    boolean trialed,
    List<InitialBalanceRowResponse> rows,
    InitialBalanceSummaryResponse summary,
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    InitialBalanceBookkeeping bookkeeping
) {
    public InitialBalanceListResponse(String tenantCode, int year, String enabledPeriodCode, boolean sealed,
        boolean trialed, List<InitialBalanceRowResponse> rows, InitialBalanceSummaryResponse summary) {
        this(tenantCode, year, enabledPeriodCode, sealed, trialed, rows, summary, null);
    }
}
