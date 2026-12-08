package com.fms.fund;

public record FundVoucherRecommendation(
    String transactionNo,
    String actionGroup,
    String recommendedAction,
    String accountingSource,
    String matchBasis,
    String blockerReason,
    String voucherStatus,
    String reconciliationStatus,
    String evidenceSummary,
    int candidateCount,
    Long ruleId,
    Integer ruleVersion
) {}
