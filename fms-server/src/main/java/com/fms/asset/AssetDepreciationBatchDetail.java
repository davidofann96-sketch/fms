package com.fms.asset;

import java.math.BigDecimal;

public record AssetDepreciationBatchDetail(
    long assetId,
    String assetCode,
    String assetName,
    String departmentCode,
    String expenseSubjectCode,
    BigDecimal currentDepreciation,
    BigDecimal accumulatedBefore,
    BigDecimal netValueBefore,
    BigDecimal accumulatedAfter,
    BigDecimal netValueAfter,
    String depreciationMethod,
    int usefulYears,
    BigDecimal residualRate,
    String calculationFormula
) {
    public AssetDepreciationBatchDetail(long assetId, String assetCode, String assetName, String departmentCode,
        String expenseSubjectCode, BigDecimal currentDepreciation, BigDecimal accumulatedBefore,
        BigDecimal netValueBefore, BigDecimal accumulatedAfter, BigDecimal netValueAfter) {
        this(assetId, assetCode, assetName, departmentCode, expenseSubjectCode, currentDepreciation,
            accumulatedBefore, netValueBefore, accumulatedAfter, netValueAfter, "", 0, BigDecimal.ZERO, "");
    }
}
