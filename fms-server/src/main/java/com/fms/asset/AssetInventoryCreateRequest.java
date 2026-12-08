package com.fms.asset;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;

public record AssetInventoryCreateRequest(
    @NotBlank String tenantCode,
    @NotBlank String inventoryName,
    @NotNull LocalDate inventoryDate,
    String scopeCategoryCode,
    String scopeDepartmentCode
) {
}
