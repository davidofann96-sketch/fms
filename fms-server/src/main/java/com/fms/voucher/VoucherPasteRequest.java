package com.fms.voucher;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

public record VoucherPasteRequest(
    @NotBlank String tenantCode,
    @Min(VoucherPeriodInput.FIRST_DATED_YEAR) @Max(VoucherPeriodInput.LAST_YEAR)
    @JsonDeserialize(using = VoucherPeriodInput.class) int year,
    @Min(VoucherPeriodInput.FIRST_MONTH) @Max(VoucherPeriodInput.LAST_MONTH)
    @JsonDeserialize(using = VoucherPeriodInput.class) int month,
    @NotBlank String content
) {
}
