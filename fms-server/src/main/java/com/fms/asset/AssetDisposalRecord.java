package com.fms.asset;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

public record AssetDisposalRecord(
    long disposalId,
    String tenantCode,
    long assetId,
    String assetCode,
    String assetName,
    String disposalNo,
    LocalDate disposalDate,
    String disposalMethod,
    String disposalReason,
    BigDecimal originalValue,
    BigDecimal accumulatedDepreciation,
    BigDecimal netValue,
    BigDecimal disposalIncome,
    BigDecimal disposalExpense,
    BigDecimal gainOrLoss,
    long voucherId,
    String voucherInternalNo,
    String status,
    LocalDateTime createdAt
) {
}
