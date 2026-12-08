package com.fms.asset;

import jakarta.validation.constraints.NotBlank;

public record FixedAssetPostingRequest(
    @NotBlank String tenantCode,
    String counterpartSubjectCode
) {
}
