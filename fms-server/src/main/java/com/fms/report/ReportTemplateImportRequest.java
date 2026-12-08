package com.fms.report;

public record ReportTemplateImportRequest(
    String templateName,
    String accountingStandard,
    String reportType,
    String content
) {
}
