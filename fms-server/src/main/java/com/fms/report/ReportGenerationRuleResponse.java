package com.fms.report;

import java.util.List;

public record ReportGenerationRuleResponse(
    String templateCode,
    String templateName,
    String reportType,
    String periodType,
    String periodLabel,
    String trialBasis,
    String generationMode,
    boolean enabled,
    String ruleName,
    List<String> periodTypes
) {
    public ReportGenerationRuleResponse {
        periodTypes = periodTypes == null || periodTypes.isEmpty()
            ? (periodType == null || periodType.isBlank() ? List.of() : List.of(periodType))
            : List.copyOf(periodTypes);
    }

    public ReportGenerationRuleResponse(
        String templateCode, String templateName, String reportType, String periodType,
        String periodLabel, String trialBasis, String generationMode, boolean enabled, String ruleName
    ) {
        this(templateCode, templateName, reportType, periodType, periodLabel, trialBasis, generationMode, enabled, ruleName, List.of(periodType));
    }

    public ReportGenerationRuleResponse(
        String templateCode,
        String templateName,
        String reportType,
        String periodType,
        String periodLabel,
        String trialBasis,
        String generationMode,
        boolean enabled
    ) {
        this(
            templateCode, templateName, reportType, periodType, periodLabel,
            trialBasis, generationMode, enabled, templateName + periodLabel + "生成规则", List.of(periodType)
        );
    }

    public boolean supports(String targetPeriodType) {
        return periodTypes.contains(targetPeriodType);
    }
}
