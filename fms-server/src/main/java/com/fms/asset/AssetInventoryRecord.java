package com.fms.asset;

import java.time.LocalDate;
import java.time.LocalDateTime;

public record AssetInventoryRecord(
    long inventoryId,
    String tenantCode,
    String inventoryNo,
    String inventoryName,
    LocalDate inventoryDate,
    String scopeCategoryCode,
    String scopeDepartmentCode,
    String status,
    LocalDateTime createdAt,
    LocalDateTime updatedAt
) {
    AssetInventoryRecord withIssuedId(long id) {
        String number = "INV-" + inventoryDate.getYear() + String.format("%02d", inventoryDate.getMonthValue())
            + "-" + String.format("%04d", id);
        return new AssetInventoryRecord(id, tenantCode, number, inventoryName, inventoryDate, scopeCategoryCode,
            scopeDepartmentCode, status, createdAt, updatedAt);
    }
}
