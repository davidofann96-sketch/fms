package com.fms.fund;

import jakarta.validation.constraints.NotBlank;
import java.math.BigDecimal;

public record FundVoucherRuleRequest(
    @NotBlank String tenantCode, @NotBlank String ruleName, String accountCode, @NotBlank String direction,
    String settlementMethodCode, String counterpartyKeyword, String summaryKeyword, BigDecimal minAmount,
    BigDecimal maxAmount, @NotBlank String effectiveStart, @NotBlank String effectiveEnd, int priority,
    @NotBlank String counterpartSubjectCode, boolean enabled, boolean automatic
) {}
