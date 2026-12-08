package com.fms.fund;

import java.math.BigDecimal;
import java.time.LocalDate;

public record BankMatchedItem(
    String transactionNo,
    long statementLineId,
    LocalDate transactionDate,
    String summary,
    String direction,
    BigDecimal amount,
    String matchType
) {
}
