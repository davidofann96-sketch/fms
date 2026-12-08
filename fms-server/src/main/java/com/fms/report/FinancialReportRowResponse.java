package com.fms.report;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

public record FinancialReportRowResponse(
    String itemKey,
    String itemName,
    BigDecimal openingAmount,
    BigDecimal periodAmount,
    BigDecimal closingAmount,
    List<String> sourceSubjects,
    String formula,
    BigDecimal linkedPeriodAmount,
    BigDecimal manualPeriodAmount,
    int lineNo,
    String itemType,
    String displayType,
    int indentLevel,
    Boolean bold,
    Boolean visible,
    Map<String, BigDecimal> comparisonAmounts
) {
    public FinancialReportRowResponse(
        String itemKey,
        String itemName,
        BigDecimal openingAmount,
        BigDecimal periodAmount,
        BigDecimal closingAmount
    ) {
        this(itemKey, itemName, openingAmount, periodAmount, closingAmount, List.of(), "", null, null,
            0, "数据行", "项目", 0, false, true, Map.of());
    }

    public FinancialReportRowResponse(
        String itemKey,
        String itemName,
        BigDecimal openingAmount,
        BigDecimal periodAmount,
        BigDecimal closingAmount,
        List<String> sourceSubjects,
        String formula
    ) {
        this(itemKey, itemName, openingAmount, periodAmount, closingAmount, sourceSubjects, formula, null, null,
            0, "数据行", "项目", 0, false, true, Map.of());
    }

    public FinancialReportRowResponse(
        String itemKey,
        String itemName,
        BigDecimal openingAmount,
        BigDecimal periodAmount,
        BigDecimal closingAmount,
        List<String> sourceSubjects,
        String formula,
        BigDecimal linkedPeriodAmount,
        BigDecimal manualPeriodAmount
    ) {
        this(itemKey, itemName, openingAmount, periodAmount, closingAmount, sourceSubjects, formula,
            linkedPeriodAmount, manualPeriodAmount, 0, "数据行", "项目", 0, false, true, Map.of());
    }

    public FinancialReportRowResponse withLayout(
        int lineNo, String itemType, String displayType, int indentLevel, Boolean bold, Boolean visible
    ) {
        return new FinancialReportRowResponse(
            itemKey, itemName, openingAmount, periodAmount, closingAmount, sourceSubjects, formula,
            linkedPeriodAmount, manualPeriodAmount, lineNo, itemType, displayType, indentLevel,
            Boolean.TRUE.equals(bold), visible == null || visible, comparisonAmounts == null ? Map.of() : comparisonAmounts
        );
    }

    public FinancialReportRowResponse withComparisonAmounts(Map<String, BigDecimal> amounts) {
        return new FinancialReportRowResponse(
            itemKey, itemName, openingAmount, periodAmount, closingAmount, sourceSubjects, formula,
            linkedPeriodAmount, manualPeriodAmount, lineNo, itemType, displayType, indentLevel,
            Boolean.TRUE.equals(bold), visible == null || visible, amounts == null ? Map.of() : Map.copyOf(amounts)
        );
    }
}
