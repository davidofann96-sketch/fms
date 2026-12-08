package com.fms.report;

import java.math.BigDecimal;

public record CashFlowManualItemRequest(
    String tenantCode,
    int year,
    int month,
    String itemKey,
    BigDecimal periodAmount,
    String remark
) {
}
