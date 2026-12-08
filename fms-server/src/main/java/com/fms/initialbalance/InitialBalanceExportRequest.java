package com.fms.initialbalance;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record InitialBalanceExportRequest(
    @NotBlank String tenantCode,
    @NotNull Integer year,
    String format,
    String category,
    String keyword,
    String auxiliaryStatus
) {
}
