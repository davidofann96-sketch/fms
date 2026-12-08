package com.fms.external;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;

public record ExternalMappingRule(long ruleId, String tenantCode, String documentType, String ruleName,
                                  String voucherType, int accountingYear, int priority, boolean enabled, List<ExternalMappingEntry> entries) {
    public ExternalMappingRule {
        entries = List.copyOf(entries);
    }

    public ExternalMappingRule(String tenantCode, String documentType, String ruleName, String voucherType,
                        boolean enabled, List<ExternalMappingEntry> entries) {
        this(0L, tenantCode, documentType, ruleName, voucherType, 0, 100, enabled, entries);
    }

    public ExternalMappingRule(long ruleId, String tenantCode, String documentType, String ruleName, String voucherType,
                               boolean enabled, List<ExternalMappingEntry> entries) {
        this(ruleId, tenantCode, documentType, ruleName, voucherType, 0, 100, enabled, entries);
    }

    public void validate() {
        if (documentType == null || documentType.isBlank()) {
            throw new IllegalArgumentException("单据类型不能为空");
        }
        if (ruleName == null || ruleName.isBlank()) {
            throw new IllegalArgumentException("规则名称不能为空");
        }
        if (entries.isEmpty()) {
            throw new IllegalArgumentException("映射规则至少需要一条分录");
        }
    }

    public void validateFor(BigDecimal amount, BigDecimal taxAmount) {
        validate();
        if (!isBalancedFor(amount, taxAmount)) {
            throw new IllegalArgumentException("映射规则借贷不平衡");
        }
    }

    public boolean isBalancedFor(BigDecimal amount, BigDecimal taxAmount) {
        BigDecimal debit = BigDecimal.ZERO;
        BigDecimal credit = BigDecimal.ZERO;
        for (ExternalMappingEntry entry : entries) {
            BigDecimal value = new ExternalMappingAmountCalculator().calculate(entry.amountSource(), amount, taxAmount, entry.fixedAmount());
            if ("DEBIT".equals(entry.direction())) debit = debit.add(value);
            if ("CREDIT".equals(entry.direction())) credit = credit.add(value);
        }
        return debit.compareTo(credit) == 0;
    }

    public List<BigDecimal> entryAmounts(BigDecimal amount, BigDecimal taxAmount) {
        return entries.stream().sorted(Comparator.comparingInt(ExternalMappingEntry::sequence))
            .map(entry -> new ExternalMappingAmountCalculator().calculate(entry.amountSource(), amount, taxAmount, entry.fixedAmount())).toList();
    }
}
