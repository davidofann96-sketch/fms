package com.fms.report;

import java.time.Instant;
import java.util.List;

record ReportTemplateVersionSnapshot(
    String versionCode,
    Instant publishedAt,
    List<ReportTemplateLineResponse> lines,
    String reason,
    String operator,
    String changeSummary
) {
    ReportTemplateVersionSnapshot(String versionCode, Instant publishedAt, List<ReportTemplateLineResponse> lines) {
        this(versionCode, publishedAt, lines, "历史版本", "system", "历史版本数据");
    }
}
