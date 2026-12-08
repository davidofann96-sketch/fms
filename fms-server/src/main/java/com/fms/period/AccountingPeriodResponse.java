package com.fms.period;

import java.time.LocalDate;
import java.util.List;

public record AccountingPeriodResponse(
    String id,
    String tenantCode,
    int year,
    int month,
    String periodName,
    LocalDate startDate,
    LocalDate endDate,
    String status,
    boolean current,
    int carriedRuleCount,
    int enabledRuleCount,
    int draftVoucherCount,
    List<PeriodImpactResponse> impacts
) {
}
