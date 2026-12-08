package com.fms.initialbalance;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import java.math.BigDecimal;

public record InitialBalanceDetailResponse(
    String dimensionName,
    String dimensionValue,
    @JsonSerialize(using = ToStringSerializer.class) BigDecimal debitAmount,
    @JsonSerialize(using = ToStringSerializer.class) BigDecimal creditAmount,
    String remark
) {
}
