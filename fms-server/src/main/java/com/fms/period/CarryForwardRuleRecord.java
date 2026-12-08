package com.fms.period;

public record CarryForwardRuleRecord(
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
    CarryForwardRuleRecord withEditableFields(
        String nextRuleName,
        String nextSourceScope,
        String nextTargetSubjectCode,
        String nextDirection,
        String nextFrequency,
        boolean nextEnabled
    ) {
        return new CarryForwardRuleRecord(
            ruleCode,
            tenantCode,
            nextRuleName,
            nextSourceScope,
            nextTargetSubjectCode,
            nextDirection,
            nextFrequency,
            nextEnabled,
            systemPreset
        );
    }

    CarryForwardRuleRecord withEnabled(boolean nextEnabled) {
        return new CarryForwardRuleRecord(
            ruleCode,
            tenantCode,
            ruleName,
            sourceScope,
            targetSubjectCode,
            direction,
            frequency,
            nextEnabled,
            systemPreset
        );
    }
}
