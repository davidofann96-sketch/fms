package com.fms.fund;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record FundVoucherRule(
    long ruleId, String tenantCode, String ruleName, int version, String accountCode, String direction,
    String settlementMethodCode, String counterpartyKeyword, String summaryKeyword, BigDecimal minAmount,
    BigDecimal maxAmount, String effectiveStart, String effectiveEnd, int priority, String counterpartSubjectCode,
    boolean enabled, boolean automatic, LocalDateTime createdAt
) {}
