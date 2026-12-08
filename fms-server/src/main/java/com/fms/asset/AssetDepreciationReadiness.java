package com.fms.asset;

import java.math.BigDecimal;
import java.util.List;

public record AssetDepreciationReadiness(
    int year,
    int month,
    boolean ready,
    int assetCount,
    BigDecimal totalAmount,
    List<String> blockers
) {
    public AssetDepreciationReadiness {
        blockers = List.copyOf(blockers);
    }
}
