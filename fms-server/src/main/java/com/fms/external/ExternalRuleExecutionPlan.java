package com.fms.external;

record ExternalRuleExecutionPlan(
    ExternalRuleVersion version,
    ExternalMappingRule accountingRule
) {}
