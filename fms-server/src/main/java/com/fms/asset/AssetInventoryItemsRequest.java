package com.fms.asset;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;

public record AssetInventoryItemsRequest(
    @NotBlank String tenantCode,
    @Valid @NotEmpty List<AssetInventoryItemCommand> items
) {
}
