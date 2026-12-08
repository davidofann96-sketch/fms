package com.fms.auxiliary;

import java.time.LocalDateTime;

/** 按 auxiliary_rule_change 固定列读取的持久化行；JSON 快照保持原文。 */
public record AuxiliaryRuleChangeRow(
    long changeId,
    int year,
    String versionCode,
    long ruleId,
    String beforeRuleJson,
    String afterRuleJson,
    String effectiveAtIso,
    String operatorIdentifier,
    String changeReason,
    LocalDateTime createTime
) {
}
