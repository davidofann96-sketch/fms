package com.fms.fund;

import java.math.BigDecimal;
import java.util.List;

public record BankReconciliationResult(
    long reconciliationId,
    String tenantCode,
    int year,
    int month,
    String accountCode,
    List<BankMatchedItem> matched,
    List<FundTransactionResponse> companyUnmatched,
    List<BankStatementLineResponse> bankUnmatched,
    BigDecimal companyBookBalance,
    BigDecimal bankStatementBalance,
    boolean completed,
    BankBalanceAdjustment adjustment
) {
}
