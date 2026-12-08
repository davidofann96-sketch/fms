package com.fms.external;

import java.math.BigDecimal;
import java.util.List;

record ExternalRuleSample(BigDecimal amount, BigDecimal taxAmount, List<ExternalDocumentDetail> details) {
    ExternalRuleSample {
        details = details == null ? List.of() : List.copyOf(details);
    }
}
