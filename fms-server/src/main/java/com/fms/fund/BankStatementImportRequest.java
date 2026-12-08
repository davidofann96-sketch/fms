package com.fms.fund;

import java.util.List;

public record BankStatementImportRequest(
    String tenantCode,
    int year,
    int month,
    String accountCode,
    List<BankStatementLineRequest> lines
) {
}
