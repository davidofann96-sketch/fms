package com.fms.fund;

public record BankManualMatchRequest(
    String tenantCode,
    long reconciliationId,
    String transactionNo,
    long statementLineId
) {
}
