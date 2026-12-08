package com.fms.period;

import java.util.List;

public record AccountingPeriodListResponse(
    String tenantCode,
    int year,
    List<AccountingPeriodResponse> periods
) {
}
