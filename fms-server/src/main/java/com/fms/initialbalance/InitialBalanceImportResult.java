package com.fms.initialbalance;

import java.util.List;

public record InitialBalanceImportResult(
    int successCount,
    int failureCount,
    List<InitialBalanceImportError> errors,
    List<InitialBalanceRowResponse> importedRows
) {
}
