package com.fms.fund;

import java.math.BigDecimal;
import java.time.LocalDate;

public record BankStatementLineResponse(
    long statementLineId,
    LocalDate transactionDate,
    String summary,
    BigDecimal incomeAmount,
    BigDecimal expenseAmount,
    BigDecimal balance,
    String bankSerialNo
) {
    static BankStatementLineResponse from(BankStatementLine line) {
        return new BankStatementLineResponse(line.statementLineId(), line.transactionDate(), line.summary(),
            line.incomeAmount(), line.expenseAmount(), line.balance(), line.bankSerialNo());
    }
}
