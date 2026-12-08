package com.fms.fund;

import jakarta.validation.constraints.NotBlank;
import java.util.List;

public record FundVoucherBatchRequest(@NotBlank String tenantCode, int year, int month,
    List<String> transactionNos) {}
