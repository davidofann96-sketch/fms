package com.fms.external;

import java.math.BigDecimal;

public record ExternalMappingEntry(
    int sequence,
    String subjectCode,
    String direction,
    String amountSource,
    BigDecimal fixedAmount,
    String summaryTemplate,
    String subjectVersionCode,
    String aggregation,
    String groupBy
) {
    public ExternalMappingEntry {
        aggregation = ExternalRuleAggregation.from(aggregation).name();
    }

    public ExternalMappingEntry(
        int sequence, String subjectCode, String direction, String amountSource,
        BigDecimal fixedAmount, String summaryTemplate
    ) {
        this(sequence, subjectCode, direction, amountSource, fixedAmount, summaryTemplate, null, "DOCUMENT", null);
    }

    public ExternalMappingEntry(
        int sequence, String subjectCode, String direction, String amountSource,
        BigDecimal fixedAmount, String summaryTemplate, String subjectVersionCode
    ) {
        this(sequence, subjectCode, direction, amountSource, fixedAmount, summaryTemplate, subjectVersionCode, "DOCUMENT", null);
    }

    public ExternalMappingEntry(
        int sequence, String subjectCode, String direction, String amountSource,
        BigDecimal fixedAmount, String summaryTemplate, String subjectVersionCode,
        ExternalRuleAggregation aggregation, String groupBy
    ) {
        this(sequence, subjectCode, direction, amountSource, fixedAmount, summaryTemplate,
            subjectVersionCode, aggregation == null ? null : aggregation.name(), groupBy);
    }
}
