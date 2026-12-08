package com.fms.ledger;

import java.util.List;

public record GeneralLedgerResponse(
    String tenantCode,
    int year,
    int month,
    String subjectCode,
    String subjectName,
    String basis,
    List<GeneralLedgerRowResponse> rows
) {
}
