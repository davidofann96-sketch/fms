package com.fms.ledger;

import java.util.List;

public record DetailLedgerResponse(
    String tenantCode,
    int year,
    int month,
    String subjectCode,
    String subjectName,
    List<LedgerEntryRowResponse> rows
) {
}
