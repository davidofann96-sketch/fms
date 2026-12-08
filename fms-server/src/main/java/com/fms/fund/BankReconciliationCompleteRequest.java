package com.fms.fund;

public record BankReconciliationCompleteRequest(
    String tenantCode,
    long reconciliationId
) {
}
