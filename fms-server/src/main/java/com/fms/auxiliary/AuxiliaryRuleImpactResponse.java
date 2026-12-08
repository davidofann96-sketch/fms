package com.fms.auxiliary;

import java.util.List;

public record AuxiliaryRuleImpactResponse(
    long ruleId,
    String ruleName,
    String subjectScope,
    String versionCode,
    String conclusion,
    boolean hasBlockingImpact,
    List<AuxiliaryRuleImpactItemResponse> impacts,
    String coverage
) {
    @com.fasterxml.jackson.annotation.JsonProperty("ruleIdText")
    public String ruleIdText() {
        return Long.toString(ruleId);
    }

    public AuxiliaryRuleImpactResponse(long ruleId, String ruleName, String subjectScope, String versionCode,
        String conclusion, boolean hasBlockingImpact, List<AuxiliaryRuleImpactItemResponse> impacts) {
        this(ruleId, ruleName, subjectScope, versionCode, conclusion, hasBlockingImpact, impacts, "UNKNOWN");
    }
}
