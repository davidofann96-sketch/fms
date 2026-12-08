package com.fms.asset;

import jakarta.validation.constraints.NotBlank;

public record FixedAssetPostingSyncRequest(
    @NotBlank String tenantCode,
    String counterpartSubjectCode,
    boolean confirmOverwrite
) {
    FixedAssetPostingRequest postingRequest() {
        return new FixedAssetPostingRequest(tenantCode, counterpartSubjectCode);
    }
}
