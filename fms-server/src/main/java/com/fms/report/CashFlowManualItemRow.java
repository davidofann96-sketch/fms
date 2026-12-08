package com.fms.report;

import java.math.BigDecimal;
import java.util.Objects;

record CashFlowManualItemRow(
    Integer year,
    Integer month,
    String itemKey,
    BigDecimal periodAmount,
    String remark
) {
    boolean hasSameValues(CashFlowManualItemRow other) {
        return other != null && periodAmount.compareTo(other.periodAmount) == 0 && Objects.equals(remark, other.remark);
    }
}
