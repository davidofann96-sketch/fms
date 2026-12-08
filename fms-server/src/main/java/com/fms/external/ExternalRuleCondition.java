package com.fms.external;

import java.util.List;

record ExternalRuleCondition(String field, String operator, List<String> values) {
    ExternalRuleCondition {
        values = values == null ? List.of() : List.copyOf(values);
    }
}
