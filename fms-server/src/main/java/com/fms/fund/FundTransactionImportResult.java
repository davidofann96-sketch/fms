package com.fms.fund;

import java.util.List;

public record FundTransactionImportResult(
    int successCount,
    int failureCount,
    List<FundTransactionImportError> errors,
    List<FundTransactionResponse> imported
) {
}
