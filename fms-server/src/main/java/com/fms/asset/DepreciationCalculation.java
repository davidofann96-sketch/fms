package com.fms.asset;

import java.math.BigDecimal;

public record DepreciationCalculation(
    BigDecimal amount,
    BigDecimal accumulatedAfter,
    BigDecimal netValueAfter,
    boolean fullyDepreciated
) {
}
