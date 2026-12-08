package com.fms.report;

import java.util.List;

public record ReportTemplateDetailResponse(
    String templateCode,
    String templateName,
    String accountingStandard,
    String reportType,
    String source,
    String sourceTemplateCode,
    boolean enabled,
    boolean systemPreset,
    int lineCount,
    String publishStatus,
    String subjectVersionCode,
    List<ReportTemplateLineResponse> lines
) {
}
