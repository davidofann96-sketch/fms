package com.fms.period;

import java.math.BigDecimal;

public record CarryForwardEntryResponse(
    String ruleCode,
    String ruleName,
    String subjectCode,
    String direction,
    BigDecimal amount
) {
}
