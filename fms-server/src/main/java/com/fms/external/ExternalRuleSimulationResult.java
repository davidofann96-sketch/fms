package com.fms.external;

import java.math.BigDecimal;
import java.util.List;

record ExternalRuleSimulationResult(
    List<ExternalRuleSimulationEntry> entries,
    BigDecimal debit,
    BigDecimal credit,
    boolean balanced
) {
    ExternalRuleSimulationResult {
        entries = List.copyOf(entries);
    }
}
