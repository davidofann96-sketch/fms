package com.fms.asset;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

public record AssetDepreciationSettingRequest(
    @NotBlank String tenantCode,
    boolean enabled,
    @Min(2000) @Max(2100) int checkYear,
    @Min(1) @Max(12) int checkMonth
) {}
