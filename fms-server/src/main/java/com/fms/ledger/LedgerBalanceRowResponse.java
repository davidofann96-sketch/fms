package com.fms.ledger;

import java.math.BigDecimal;

/** 金额式原行；本年累计通过账簿查询DTO输出。 */
public record LedgerBalanceRowResponse(
    String subjectCode,
    String subjectName,
    String category,
    String direction,
    BigDecimal openingDebit,
    BigDecimal openingCredit,
    BigDecimal periodDebit,
    BigDecimal periodCredit,
    BigDecimal closingDebit,
    BigDecimal closingCredit,
    @com.fasterxml.jackson.annotation.JsonIgnore BigDecimal yearToDateDebit,
    @com.fasterxml.jackson.annotation.JsonIgnore BigDecimal yearToDateCredit
) {
    public LedgerBalanceRowResponse(String subjectCode, String subjectName, String category, String direction,
        BigDecimal openingDebit, BigDecimal openingCredit, BigDecimal periodDebit, BigDecimal periodCredit,
        BigDecimal closingDebit, BigDecimal closingCredit) {
        this(subjectCode, subjectName, category, direction, openingDebit, openingCredit, periodDebit, periodCredit,
            closingDebit, closingCredit, null, null);
    }
}
