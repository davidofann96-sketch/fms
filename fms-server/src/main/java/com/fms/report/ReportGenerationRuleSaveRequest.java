package com.fms.report;

import java.util.List;

public record ReportGenerationRuleSaveRequest(
    String ruleName,
    String trialBasis,
    String generationMode,
    boolean enabled,
    List<String> periodTypes
) {
}
