package com.fms.fund;

import java.util.List;

public record BankReconciliation(
    long reconciliationId,
    String tenantCode,
    int year,
    int month,
    String accountCode,
    List<BankStatementLine> statementLines,
    boolean completed,
    BankBalanceAdjustment adjustment
) {
    BankReconciliation withLines(List<BankStatementLine> lines) {
        return new BankReconciliation(reconciliationId, tenantCode, year, month, accountCode, List.copyOf(lines), completed, adjustment);
    }

    BankReconciliation completed(BankBalanceAdjustment adjustment) {
        return new BankReconciliation(reconciliationId, tenantCode, year, month, accountCode, statementLines, true, adjustment);
    }
}
