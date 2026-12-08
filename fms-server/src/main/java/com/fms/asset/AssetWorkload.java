package com.fms.asset;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record AssetWorkload(
    String tenantCode,
    long assetId,
    int year,
    int month,
    BigDecimal workload,
    LocalDateTime updatedAt
) {
}
