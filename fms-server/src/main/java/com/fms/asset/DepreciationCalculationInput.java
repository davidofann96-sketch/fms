package com.fms.asset;

import java.math.BigDecimal;

public record DepreciationCalculationInput(
    String method,
    BigDecimal capitalizationValue,
    BigDecimal residualValue,
    BigDecimal accumulatedDepreciation,
    int usefulYears,
    int usedMonths,
    BigDecimal totalWorkload,
    BigDecimal currentWorkload
) {
}
