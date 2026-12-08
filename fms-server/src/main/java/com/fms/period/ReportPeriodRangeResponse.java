package com.fms.period;

import java.time.LocalDate;
import java.util.List;

public record ReportPeriodRangeResponse(
    String tenantCode,
    int year,
    String periodType,
    int startMonth,
    int endMonth,
    List<Integer> months,
    String previousRange,
    List<String> periodIds,
    MonthSource openingSource,
    MonthSource closingSource,
    PreviousPeriod previousPeriod
) {
    public record MonthSource(String periodId, LocalDate startDate, LocalDate endDate) { }

    public record PreviousPeriod(int year, int startMonth, int endMonth, List<String> periodIds,
                                 List<Integer> missingMonths, List<Integer> disabledMonths) { }
}
