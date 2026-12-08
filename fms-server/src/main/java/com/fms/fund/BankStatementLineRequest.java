package com.fms.fund;

import java.math.BigDecimal;
import java.time.LocalDate;

public record BankStatementLineRequest(
    LocalDate transactionDate,
    String summary,
    BigDecimal incomeAmount,
    BigDecimal expenseAmount,
    BigDecimal balance,
    String bankSerialNo
) {
}
