package com.fms.voucher;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotBlank;

public record VoucherImportPasteRequest(@NotBlank String tenantCode,
    @JsonDeserialize(using = VoucherPeriodInput.class) int year,
    @JsonDeserialize(using = VoucherPeriodInput.class) int month, @NotBlank String content,
    @NotBlank String requestKey, @NotBlank String templateVersion) { }
