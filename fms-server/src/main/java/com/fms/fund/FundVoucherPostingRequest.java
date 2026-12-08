package com.fms.fund;

public record FundVoucherPostingRequest(
    String tenantCode,
    String counterpartSubjectCode
) {
}
