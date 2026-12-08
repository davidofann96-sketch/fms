package com.fms.asset;

import java.math.BigDecimal;

public record AssetWorkloadCommand(
    String tenantCode,
    long assetId,
    int year,
    int month,
    BigDecimal workload,
    boolean overwrite
) {
}
