package com.fms.asset;

import jakarta.validation.constraints.NotBlank;

public record AssetInventoryVoucherRequest(
    @NotBlank String tenantCode,
    long itemId
) {
}
