package com.fms.external;

import java.math.BigDecimal;

record ExternalRuleSimulationEntry(
    int sequence,
    String subjectCode,
    String direction,
    String aggregationKey,
    BigDecimal amount
) {
}
