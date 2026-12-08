package com.fms.fund;

import jakarta.validation.constraints.NotBlank;

public record FundVoucherUnlinkRequest(
    @NotBlank String tenantCode,
    @NotBlank String reason
) {
}
