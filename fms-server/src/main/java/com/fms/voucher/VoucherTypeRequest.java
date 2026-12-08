package com.fms.voucher;

import jakarta.validation.constraints.NotBlank;

public record VoucherTypeRequest(
    @NotBlank String tenantCode,
    @NotBlank String typeCode,
    @NotBlank String typeName,
    @NotBlank String voucherWord,
    @NotBlank String numberPrefix,
    @NotBlank String numberRule,
    boolean defaultType,
    boolean enabled
) {
}
