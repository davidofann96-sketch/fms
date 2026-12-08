package com.fms.auxiliary;

import java.util.List;

public record AuxiliaryValueImportResult(
    int successCount,
    int failureCount,
    List<AuxiliaryValueImportError> errors,
    List<AuxiliaryValueResponse> importedValues,
    String operationId,
    String status,
    int inputCount,
    int unprocessedCount,
    int unknownCount
) {
    public AuxiliaryValueImportResult(int successCount, int failureCount, List<AuxiliaryValueImportError> errors,
        List<AuxiliaryValueResponse> importedValues) {
        this(successCount, failureCount, errors, importedValues, null, null, successCount + failureCount, 0, 0);
    }
}
