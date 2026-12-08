package com.fms.fund;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.time.LocalDate;

public record FundTransactionRequest(
    @NotBlank String tenantCode,
    int year,
    int month,
    @NotNull LocalDate transactionDate,
    @NotBlank String businessType,
    String accountCode,
    String fromAccountCode,
    String toAccountCode,
    String settlementMethodCode,
    @NotNull @Positive BigDecimal amount,
    String settlementNo,
    @NotBlank String summary,
    String counterparty,
    String supplierValueCode,
    String remark
) {
}
