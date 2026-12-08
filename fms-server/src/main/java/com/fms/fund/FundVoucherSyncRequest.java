package com.fms.fund;

public record FundVoucherSyncRequest(
    String tenantCode,
    String counterpartSubjectCode,
    boolean confirmOverwrite
) {
}
