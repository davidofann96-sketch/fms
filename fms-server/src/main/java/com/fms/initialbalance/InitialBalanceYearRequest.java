package com.fms.initialbalance;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record InitialBalanceYearRequest(
    @NotBlank String tenantCode,
    @NotNull Integer year
) {
}
