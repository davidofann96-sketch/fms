package com.fms.asset;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record AssetCategory(
    long categoryId,
    String tenantCode,
    String categoryCode,
    String parentCode,
    String categoryName,
    int level,
    int defaultUsefulYears,
    BigDecimal residualRate,
    String defaultMethod,
    String assetSubjectCode,
    String accumulatedDepreciationSubjectCode,
    String impairmentSubjectCode,
    boolean enabled,
    String sourceType,
    String originalCategoryCode,
    LocalDateTime createdAt,
    LocalDateTime updatedAt
) {
}
