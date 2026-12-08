package com.fms.report;

import java.util.List;

public record ReportTemplatePreviewResponse(
    String templateCode,
    String templateName,
    String reportType,
    int year,
    int month,
    List<ReportTemplatePreviewRowResponse> rows
) {
}
