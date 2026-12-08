package com.fms.asset;

import java.time.LocalDate;

public record FixedAssetPostingStatus(
    long assetId,
    String postingStatus,
    Long linkedVoucherId,
    String internalNo,
    String formalNo,
    String voucherStatus,
    boolean manualModified,
    String differenceStatus,
    String templateName,
    LocalDate voucherDate
) {
}
