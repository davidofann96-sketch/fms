package com.fms.period;

import java.time.LocalDate;

public record EnabledAccountingPeriodResponse(
    String tenantCode,
    int year,
    int month,
    String periodId,
    String periodCode,
    LocalDate startDate,
    LocalDate endDate,
    boolean adjustable,
    String restrictionReason
) {
}
