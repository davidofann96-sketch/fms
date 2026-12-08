package com.fms.fund;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

public record FundTransaction(
    long transactionId,
    String tenantCode,
    String transactionNo,
    int year,
    int month,
    LocalDate transactionDate,
    String businessType,
    String accountCode,
    String accountName,
    String fromAccountCode,
    String fromAccountName,
    String toAccountCode,
    String toAccountName,
    String settlementMethodCode,
    String settlementMethodName,
    BigDecimal amount,
    String settlementNo,
    String summary,
    String counterparty,
    String supplierValueCode,
    String remark,
    String voucherNo,
    String status,
    LocalDateTime createdAt,
    LocalDateTime updatedAt
) {
}
