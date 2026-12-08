package com.fms.period;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;

public record AccountingPeriodCreateRequest(
    @NotBlank String tenantCode,
    @NotNull @Min(1) @Max(9999) Integer year,
    @NotNull @Min(1) @Max(12) Integer month,
    @NotBlank String periodName,
    @NotNull LocalDate startDate,
    @NotNull LocalDate endDate
) {
}
