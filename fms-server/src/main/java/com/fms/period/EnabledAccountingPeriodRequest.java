package com.fms.period;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

public record EnabledAccountingPeriodRequest(
    @NotBlank String tenantCode,
    int year,
    @Min(1) @Max(12) int month
) {
}
