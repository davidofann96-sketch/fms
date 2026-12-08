package com.fms.fund;

import jakarta.validation.constraints.NotBlank;

public record SettlementMethodRequest(
    @NotBlank String tenantCode,
    @NotBlank String methodCode,
    @NotBlank String methodName,
    boolean enabled
) {
}
