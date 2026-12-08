package com.fms.asset;

import java.time.LocalDate;
import java.util.List;

public record AssetInventoryResult(
    long inventoryId,
    String inventoryNo,
    String inventoryName,
    LocalDate inventoryDate,
    String status,
    List<AssetInventoryItem> items
) {
}
