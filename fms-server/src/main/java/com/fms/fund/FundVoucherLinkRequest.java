package com.fms.fund;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

public record FundVoucherLinkRequest(
    @NotBlank String tenantCode,
    @Positive long voucherId,
    @NotBlank String confirmationBasis
) {}
