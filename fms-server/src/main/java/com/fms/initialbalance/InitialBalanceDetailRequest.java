package com.fms.initialbalance;

import java.math.BigDecimal;

public record InitialBalanceDetailRequest(
    String dimensionName,
    String dimensionValue,
    BigDecimal debitAmount,
    BigDecimal creditAmount,
    String remark
) {
}
