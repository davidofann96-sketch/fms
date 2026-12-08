package com.fms.voucher;

import jakarta.validation.constraints.NotBlank;

public record VoucherSummarySaveRequest(
    @NotBlank String tenantCode,
    String category,
    @NotBlank String summaryText
) {
}
