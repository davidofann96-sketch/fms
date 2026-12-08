package com.fms.fund;

import jakarta.validation.constraints.NotBlank;

public record BankStatementRouteRequest(
    @NotBlank String tenantCode,
    long reconciliationId,
    long statementLineId,
    @NotBlank String settlementMethodCode,
    String counterparty,
    String remark
) {
}
