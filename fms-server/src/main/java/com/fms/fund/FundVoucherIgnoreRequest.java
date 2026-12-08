package com.fms.fund;

import jakarta.validation.constraints.NotBlank;

public record FundVoucherIgnoreRequest(
    @NotBlank String tenantCode,
    @NotBlank String reason
) {}
