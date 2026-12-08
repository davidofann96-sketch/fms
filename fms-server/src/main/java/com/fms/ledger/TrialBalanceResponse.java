package com.fms.ledger;

import java.util.List;

public record TrialBalanceResponse(
    String tenantCode,
    int year,
    int month,
    List<LedgerBalanceRowResponse> rows,
    LedgerSummaryResponse summary
) {
}
