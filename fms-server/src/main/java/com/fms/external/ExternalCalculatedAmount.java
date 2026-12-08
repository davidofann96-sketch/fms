package com.fms.external;

import java.math.BigDecimal;
import java.util.List;

record ExternalCalculatedAmount(String key, BigDecimal amount, List<String> sourceLineNos) {
    ExternalCalculatedAmount {
        sourceLineNos = sourceLineNos == null ? List.of() : List.copyOf(sourceLineNos);
    }

    ExternalCalculatedAmount(String key, BigDecimal amount) {
        this(key, amount, List.of());
    }
}
