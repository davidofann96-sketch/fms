package com.fms.ledger;

import java.util.List;

public record JournalLedgerResponse(
    String tenantCode,
    int year,
    int month,
    List<LedgerEntryRowResponse> rows
) {
}
