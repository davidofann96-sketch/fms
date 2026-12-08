package com.fms.asset;

import java.math.BigDecimal;
import java.time.LocalDate;

public record AssetDisposalResult(
    long disposalId,
    String disposalNo,
    long assetId,
    String assetCode,
    String assetName,
    LocalDate disposalDate,
    String disposalMethod,
    BigDecimal originalValue,
    BigDecimal accumulatedDepreciation,
    BigDecimal netValue,
    BigDecimal disposalIncome,
    BigDecimal disposalExpense,
    BigDecimal gainOrLoss,
    long voucherId,
    String voucherInternalNo,
    String status
) {
}
