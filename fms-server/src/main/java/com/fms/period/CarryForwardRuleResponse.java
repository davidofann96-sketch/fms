package com.fms.period;

public record CarryForwardRuleResponse(
    String ruleCode,
    String tenantCode,
    String ruleName,
    String sourceScope,
    String targetSubjectCode,
    String direction,
    String frequency,
    boolean enabled,
    boolean systemPreset
) {
}
