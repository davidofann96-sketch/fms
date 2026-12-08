package com.fms.asset;

import java.math.BigDecimal;

public record AssetDepreciationPreviewItem(
    long assetId,
    String assetCode,
    String assetName,
    String categoryCode,
    BigDecimal capitalizationValue,
    BigDecimal accumulatedBefore,
    BigDecimal currentDepreciation,
    BigDecimal accumulatedAfter,
    BigDecimal netValueAfter,
    String depreciationMethod,
    BigDecimal totalWorkload,
    BigDecimal currentWorkload
) {
}
