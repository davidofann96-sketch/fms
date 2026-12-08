package com.fms.asset;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

public record AssetDepreciationPostingRequest(
    @NotBlank String tenantCode,
    @Min(2000) @Max(2100) int year,
    @Min(1) @Max(12) int month
) {
}
