package com.fms.external;

import java.util.List;
import java.util.Comparator;

class ExternalMappingRuleResolver {
    ExternalMappingRule resolve(List<ExternalMappingRule> rules, String documentType, int accountingYear) {
        return rules.stream()
            .filter(ExternalMappingRule::enabled)
            .filter(rule -> rule.documentType().equals(documentType))
            .filter(rule -> rule.accountingYear() == accountingYear)
            .min(Comparator.comparingInt(ExternalMappingRule::priority).thenComparingLong(ExternalMappingRule::ruleId))
            .orElse(null);
    }
}
