package com.fms.external;

import java.time.LocalDate;
import java.util.List;

record ExternalRuleDraftCommand(
    Long stableRuleId,
    String sourceCode,
    String documentType,
    LocalDate effectiveFrom,
    LocalDate effectiveTo,
    int priority,
    List<ExternalRuleCondition> conditions,
    List<ExternalMappingEntry> entries
) {}
