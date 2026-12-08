package com.fms.voucher;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;

public record VoucherExportRequest(
    @NotBlank String tenantCode,
    @Min(VoucherPeriodInput.FIRST_YEAR) @Max(VoucherPeriodInput.LAST_YEAR)
    @JsonDeserialize(using = VoucherPeriodInput.class) int year,
    @Min(VoucherPeriodInput.FIRST_MONTH) @Max(VoucherPeriodInput.LAST_MONTH)
    @JsonDeserialize(using = VoucherPeriodInput.class) Integer month,
    @NotBlank String format,
    @NotEmpty @JsonDeserialize(contentUsing = VoucherBatchRequest.VoucherIdDeserializer.class) List<Long> voucherIds
) {
}
