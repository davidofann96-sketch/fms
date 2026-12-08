package com.fms.fund;

import java.math.BigDecimal;
import java.time.LocalDateTime;

record FundVoucherRulePersistenceRow(
    Long id,
    Integer version,
    String ruleName,
    String accountCode,
    String direction,
    String settlementMethodCode,
    String counterpartyKeyword,
    String summaryKeyword,
    BigDecimal minAmount,
    BigDecimal maxAmount,
    String effectiveStart,
    String effectiveEnd,
    Integer priority,
    String counterpartSubjectCode,
    Integer enabled,
    Integer automatic,
    String createdAtText
) {
    FundVoucherRulePersistenceRow checked() {
        if ((id != null && id <= 0) || version == null || version <= 0 || priority == null
            || !FundCodeBytes.flag(enabled) || !FundCodeBytes.flag(automatic)) throw invalid();
        FundCodeBytes.decimal(minAmount);
        FundCodeBytes.decimal(maxAmount);
        if (createdAtText != null) {
            try {
                LocalDateTime.parse(createdAtText);
            } catch (RuntimeException invalidTimestamp) {
                throw invalid();
            }
        }
        return this;
    }

    FundVoucherRule toRule(String tenantCode) {
        checked();
        if (id == null || id <= 0) throw invalid();
        return new FundVoucherRule(id, tenantCode, ruleName, version, accountCode, direction,
            settlementMethodCode, counterpartyKeyword, summaryKeyword, minAmount, maxAmount,
            effectiveStart, effectiveEnd, priority, counterpartSubjectCode, enabled == 1,
            automatic == 1, createdAtText == null ? null : LocalDateTime.parse(createdAtText));
    }

    static FundVoucherRulePersistenceRow fromRule(FundVoucherRule rule) {
        if (rule == null || rule.ruleId() < 0) throw invalid();
        return new FundVoucherRulePersistenceRow(rule.ruleId() == 0 ? null : rule.ruleId(), rule.version(),
            rule.ruleName(), rule.accountCode(), rule.direction(), rule.settlementMethodCode(),
            rule.counterpartyKeyword(), rule.summaryKeyword(), FundCodeBytes.decimal(rule.minAmount()),
            FundCodeBytes.decimal(rule.maxAmount()),
            rule.effectiveStart(), rule.effectiveEnd(), rule.priority(), rule.counterpartSubjectCode(),
            rule.enabled() ? 1 : 0, rule.automatic() ? 1 : 0,
            rule.createdAt() == null ? null : rule.createdAt().toString()).checked();
    }

    FundVoucherRulePersistenceRow withId(long newId) {
        return new FundVoucherRulePersistenceRow(newId, version, ruleName, accountCode, direction,
            settlementMethodCode, counterpartyKeyword, summaryKeyword, minAmount, maxAmount, effectiveStart,
            effectiveEnd, priority, counterpartSubjectCode, enabled, automatic, createdAtText).checked();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("企业资金制证规则存储事实不符合范围或完整性约束");
    }
}
