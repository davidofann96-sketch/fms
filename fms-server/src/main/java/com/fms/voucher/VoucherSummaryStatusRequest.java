package com.fms.voucher;

import jakarta.validation.constraints.NotBlank;

public record VoucherSummaryStatusRequest(
    @NotBlank String tenantCode,
    boolean enabled
) {
}
