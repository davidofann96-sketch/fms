package com.fms.asset;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record AssetDepreciationBatch(
    long batchId,
    String tenantCode,
    int year,
    int month,
    String batchNo,
    BigDecimal totalAmount,
    long voucherId,
    String voucherInternalNo,
    String status,
    List<AssetDepreciationBatchDetail> details,
    LocalDateTime createdAt
) {
    public AssetDepreciationBatch {
        details = details == null ? null : List.copyOf(details);
    }
}
