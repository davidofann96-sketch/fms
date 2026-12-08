package com.fms.asset;

import jakarta.validation.constraints.NotBlank;

public record FixedAssetPasteRequest(@NotBlank String tenantCode, String content) {
}
