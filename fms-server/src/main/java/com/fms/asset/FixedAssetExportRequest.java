package com.fms.asset;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.util.List;

public record FixedAssetExportRequest(
    @NotBlank String tenantCode, @NotBlank String format, @NotNull Scope scope, List<String> assetIds, Filters filters
) {
    public enum Scope { SELECTED, FILTERED }

    public record Filters(
        String keyword, String categoryCode, String departmentCode, String status,
        boolean fullyDepreciatedOnly, LocalDate purchasedFrom, LocalDate purchasedThrough
    ) {}
}
