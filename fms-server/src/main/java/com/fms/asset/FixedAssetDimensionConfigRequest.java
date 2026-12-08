package com.fms.asset;

import jakarta.validation.constraints.NotBlank;
import java.util.List;

public record FixedAssetDimensionConfigRequest(
    @NotBlank String tenantCode,
    List<String> dimensionCodes
) {
}
