package com.fms.period;

public record PeriodImpactResponse(
    String module,
    String impact,
    String handling
) {
}
