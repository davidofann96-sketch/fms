package com.fms.report;

import java.time.Instant;
import java.time.Year;

public record ReportTemplateResponse(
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
    String currentVersion,
    Instant updatedAt
) {
    public ReportTemplateResponse {
        if (subjectVersionCode != null && subjectVersionCode.contains("{年度}")) {
            subjectVersionCode = subjectVersionCode.replace("{年度}", String.valueOf(Year.now().getValue()));
        }
    }

    public ReportTemplateResponse(
        String templateCode, String templateName, String accountingStandard, String reportType, String source,
        String sourceTemplateCode, boolean enabled, boolean systemPreset, int lineCount, String publishStatus,
        String subjectVersionCode
    ) {
        this(templateCode, templateName, accountingStandard, reportType, source, sourceTemplateCode, enabled,
            systemPreset, lineCount, publishStatus, subjectVersionCode, null, null);
    }

    public ReportTemplateResponse(
        String templateCode,
        String templateName,
        String accountingStandard,
        String reportType,
        String source,
        String sourceTemplateCode,
        boolean enabled,
        boolean systemPreset,
        int lineCount,
        String publishStatus
    ) {
        this(
            templateCode, templateName, accountingStandard, reportType, source, sourceTemplateCode,
            enabled, systemPreset, lineCount, publishStatus,
            accountingStandard != null && accountingStandard.contains("小企业")
                ? "SYS-SMALL-" + Year.now().getValue() + "-v1"
                : "SYS-GENERAL-" + Year.now().getValue() + "-v1",
            null,
            null
        );
    }
}
