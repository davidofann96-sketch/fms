package com.fms.fund;

public record FundVoucherAutomationItem(String transactionNo, String status, String message,
    Long ruleId, Integer ruleVersion, Long voucherId, String voucherNo) {}
