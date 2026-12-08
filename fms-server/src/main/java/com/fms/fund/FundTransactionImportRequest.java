package com.fms.fund;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;

public record FundTransactionImportRequest(
    @NotBlank String tenantCode,
    @NotEmpty List<@Valid FundTransactionRequest> rows
) {
}
