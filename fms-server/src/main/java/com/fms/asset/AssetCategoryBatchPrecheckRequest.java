package com.fms.asset;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;

public record AssetCategoryBatchPrecheckRequest(
    @NotBlank String tenantCode, @NotNull Boolean enabled, @NotEmpty List<@NotBlank String> categoryCodes
) {}
