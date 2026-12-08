package com.fms.subject;

import java.util.List;

public record AccountingSubjectImportResult(
    int successCount,
    int failureCount,
    List<AccountingSubjectImportError> errors,
    List<AccountingSubjectResponse> importedSubjects,
    String batchId,
    String status,
    String failureReason
) {
    public AccountingSubjectImportResult(int successCount, int failureCount, List<AccountingSubjectImportError> errors,
        List<AccountingSubjectResponse> importedSubjects) {
        this(successCount, failureCount, errors, importedSubjects, null, null, null);
    }
}
