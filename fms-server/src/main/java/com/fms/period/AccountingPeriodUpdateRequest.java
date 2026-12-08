package com.fms.period;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;

public record AccountingPeriodUpdateRequest(
    @NotBlank String tenantCode,
    @NotBlank String periodName,
    @NotNull LocalDate startDate,
    @NotNull LocalDate endDate
) {
}
