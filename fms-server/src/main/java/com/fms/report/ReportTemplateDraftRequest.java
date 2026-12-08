package com.fms.report;

import java.util.List;

public record ReportTemplateDraftRequest(
    String templateName,
    List<ReportTemplateLineResponse> lines
) {
}
