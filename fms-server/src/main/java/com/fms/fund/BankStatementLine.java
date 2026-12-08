package com.fms.fund;

import java.math.BigDecimal;
import java.time.LocalDate;

public record BankStatementLine(
    long statementLineId,
    LocalDate transactionDate,
    String summary,
    BigDecimal incomeAmount,
    BigDecimal expenseAmount,
    BigDecimal balance,
    String bankSerialNo,
    String matchedTransactionNo
) {
    BankStatementLine withMatch(String transactionNo) {
        return new BankStatementLine(statementLineId, transactionDate, summary, incomeAmount, expenseAmount, balance, bankSerialNo, transactionNo);
    }
}
