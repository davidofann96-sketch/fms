package com.fms.fund;

public record BankStatementRouteResult(
    FundTransactionResponse transaction,
    BankReconciliationResult reconciliation
) {
}
