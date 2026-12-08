package com.fms.initialbalance;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record InitialBalanceSaveRequest(
    @NotBlank String tenantCode,
    @NotNull Integer year,
    BigDecimal debitAmount,
    BigDecimal creditAmount,
    LocalDate initialDate,
    String remark,
    List<InitialBalanceDetailRequest> details,
    String amount,
    List<InitialBalanceCombination.Input> combinations
) {
    public InitialBalanceSaveRequest(String tenantCode, Integer year, BigDecimal debitAmount, BigDecimal creditAmount,
        LocalDate initialDate, String remark, List<InitialBalanceDetailRequest> details, String amount) {
        this(tenantCode, year, debitAmount, creditAmount, initialDate, remark, details, amount, null);
    }
    public InitialBalanceSaveRequest(String tenantCode, Integer year, BigDecimal debitAmount, BigDecimal creditAmount,
        LocalDate initialDate, String remark, List<InitialBalanceDetailRequest> details) {
        this(tenantCode, year, debitAmount, creditAmount, initialDate, remark, details, null);
    }
}
