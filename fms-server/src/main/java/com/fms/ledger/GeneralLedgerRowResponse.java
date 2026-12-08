package com.fms.ledger;

import java.math.BigDecimal;

public record GeneralLedgerRowResponse(
    String subjectCode,
    String subjectName,
    int year,
    int month,
    String openingDirection,
    BigDecimal openingBalance,
    BigDecimal periodDebit,
    BigDecimal periodCredit,
    BigDecimal yearDebit,
    BigDecimal yearCredit,
    String closingDirection,
    BigDecimal closingBalance,
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String periodId
) {
}
