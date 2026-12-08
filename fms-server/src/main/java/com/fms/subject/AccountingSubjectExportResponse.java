package com.fms.subject;

public record AccountingSubjectExportResponse(
    String fileName,
    String contentType,
    String content
) {
}
