package com.fms.initialbalance;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import java.math.BigDecimal;

public record InitialBalanceTrialResponse(
    String tenantCode,
    int year,
    @JsonSerialize(using = ToStringSerializer.class) BigDecimal debitTotal,
    @JsonSerialize(using = ToStringSerializer.class) BigDecimal creditTotal,
    @JsonSerialize(using = ToStringSerializer.class) BigDecimal difference,
    boolean balanced,
    boolean sealed,
    boolean trialed
) {
}
