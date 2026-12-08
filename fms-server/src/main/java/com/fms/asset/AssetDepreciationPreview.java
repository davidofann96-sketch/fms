package com.fms.asset;

import java.math.BigDecimal;
import java.util.List;

public record AssetDepreciationPreview(
    int year,
    int month,
    int assetCount,
    BigDecimal totalAmount,
    List<AssetDepreciationPreviewItem> items,
    List<String> blockers
) {
    public AssetDepreciationPreview {
        items = List.copyOf(items);
        blockers = List.copyOf(blockers);
    }

    public boolean canProceed() {
        return blockers.isEmpty();
    }
}
