package com.fms.asset;

import java.math.BigDecimal;
import java.util.List;

public record AssetDepreciationPostingResult(
    long batchId,
    String batchNo,
    int year,
    int month,
    int assetCount,
    BigDecimal totalAmount,
    long voucherId,
    String voucherInternalNo,
    String status,
    List<AssetDepreciationBatchDetail> details
) {
    public AssetDepreciationPostingResult {
        details = details == null ? null : List.copyOf(details);
    }
}
