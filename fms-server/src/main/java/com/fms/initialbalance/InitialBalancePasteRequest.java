package com.fms.initialbalance;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record InitialBalancePasteRequest(
    @NotBlank String tenantCode,
    @NotNull Integer year,
    @NotBlank String content
) {
}
