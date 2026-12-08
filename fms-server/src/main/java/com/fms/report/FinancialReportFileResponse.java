package com.fms.report;

public record FinancialReportFileResponse(
    String fileName,
    String contentType,
    String content
) {
}
