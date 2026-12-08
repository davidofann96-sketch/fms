package com.fms.external;

import java.math.BigDecimal;
import java.util.List;

record ExternalRuleSimulationCommand(
    BigDecimal amount,
    BigDecimal taxAmount,
    List<ExternalDocumentDetail> details
) {
    ExternalRuleSimulationCommand {
        details = details == null ? List.of() : List.copyOf(details);
    }
}
