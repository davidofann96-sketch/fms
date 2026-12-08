package com.fms.subject;

public record AccountingSubjectImportError(
    int rowNumber,
    String message
) {
}
