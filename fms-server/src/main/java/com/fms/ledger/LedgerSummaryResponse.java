package com.fms.ledger;

import java.math.BigDecimal;

public record LedgerSummaryResponse(
    BigDecimal openingDebitTotal,
    BigDecimal openingCreditTotal,
    BigDecimal periodDebitTotal,
    BigDecimal periodCreditTotal,
    BigDecimal closingDebitTotal,
    BigDecimal closingCreditTotal,
    boolean balanced
) {
}
