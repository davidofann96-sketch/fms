package com.fms.asset;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;

public record AssetDisposalRequest(
    @NotBlank String tenantCode,
    @NotNull LocalDate disposalDate,
    @NotBlank String disposalMethod,
    @JsonAlias("reason") @NotBlank String disposalReason,
    @JsonAlias("incomeAmount") BigDecimal disposalIncome,
    @JsonAlias("expenseAmount") BigDecimal disposalExpense
) {
    public AssetDisposalRequest {
        disposalIncome = disposalIncome == null ? BigDecimal.ZERO : disposalIncome;
        disposalExpense = disposalExpense == null ? BigDecimal.ZERO : disposalExpense;
    }
}
