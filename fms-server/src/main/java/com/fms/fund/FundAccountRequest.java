package com.fms.fund;

import jakarta.validation.constraints.NotBlank;

public record FundAccountRequest(
    @NotBlank String tenantCode,
    @NotBlank String accountCode,
    @NotBlank String accountName,
    @NotBlank String accountType,
    @NotBlank String subjectCode,
    String bankName,
    String bankAccountNo,
    String branchInfo,
    String currencyCode,
    boolean enabled
) {
}
