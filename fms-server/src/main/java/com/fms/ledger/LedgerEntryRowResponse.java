package com.fms.ledger;

import java.math.BigDecimal;
import java.time.LocalDate;

public record LedgerEntryRowResponse(
    long voucherId,
    String internalNo,
    String formalNo,
    LocalDate voucherDate,
    String subjectCode,
    String subjectName,
    String summary,
    BigDecimal debitAmount,
    BigDecimal creditAmount,
    BigDecimal balance,
    long entryId,
    int entrySequence,
    String periodId,
    String voucherStatus
) {
}
