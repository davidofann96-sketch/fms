package com.fms.asset;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.math.BigDecimal;

public record AssetCategoryCommand(
    @NotBlank String tenantCode,
    @Min(2000) int year,
    @NotBlank String categoryCode,
    String parentCode,
    @NotBlank String categoryName,
    @Min(1) int defaultUsefulYears,
    @DecimalMin("0") @DecimalMax("100") BigDecimal residualRate,
    @NotBlank String defaultMethod,
    @NotBlank String assetSubjectCode,
    @NotBlank String accumulatedDepreciationSubjectCode,
    String impairmentSubjectCode,
    boolean enabled
) {
    public AssetCategoryCommand {
        parentCode = parentCode == null ? "" : parentCode.trim();
        impairmentSubjectCode = impairmentSubjectCode == null ? "" : impairmentSubjectCode.trim();
    }
}
