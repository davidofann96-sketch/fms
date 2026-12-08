package com.fms.initialbalance;

public record InitialBalanceSealStatusResponse(
    String tenantCode,
    int year,
    boolean sealed,
    boolean trialed
) {
}
