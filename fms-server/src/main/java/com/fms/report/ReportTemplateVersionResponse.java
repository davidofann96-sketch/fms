package com.fms.report;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;

public record ReportTemplateVersionResponse(
    String versionCode,
    Instant publishedAt,
    String reason,
    String operator,
    String changeSummary,
    @JsonInclude(JsonInclude.Include.NON_NULL) String configurationSha256
) {
    public ReportTemplateVersionResponse(String versionCode, Instant publishedAt, String reason, String operator,
        String changeSummary) {
        this(versionCode, publishedAt, reason, operator, changeSummary, null);
    }
}
