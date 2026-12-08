package com.fms.external;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HashSet;

class ExternalMappingAmountCalculator {
    BigDecimal calculate(String source, BigDecimal amount, BigDecimal taxAmount, BigDecimal fixedAmount) {
        BigDecimal normalizedTax = taxAmount == null ? BigDecimal.ZERO : taxAmount;
        return switch (normalizeSource(source)) {
            case "TOTAL" -> amount;
            case "NET" -> amount.subtract(normalizedTax);
            case "TAX" -> normalizedTax;
            case "FIXED" -> fixedAmount;
            default -> throw new IllegalArgumentException("不支持的金额来源: " + source);
        };
    }

    List<ExternalCalculatedAmount> calculateLines(
        String source,
        String aggregation,
        List<ExternalDocumentDetail> details,
        BigDecimal documentAmount,
        BigDecimal taxAmount,
        BigDecimal fixedAmount
    ) {
        return calculateLines(
            source, aggregation, "item_code", details, documentAmount, taxAmount, fixedAmount
        );
    }

    /**
     * 按规则分录指定的明细字段聚合。旧重载保留 item_code 默认值，仅兼容历史调用方。
     */
    List<ExternalCalculatedAmount> calculateLines(
        String source,
        String aggregation,
        String groupBy,
        List<ExternalDocumentDetail> details,
        BigDecimal documentAmount,
        BigDecimal taxAmount,
        BigDecimal fixedAmount
    ) {
        String normalizedSource = normalizeSource(source);
        if (!"FIXED".equals(normalizedSource) && fixedAmount != null) {
            throw new IllegalArgumentException("固定金额只允许用于固定金额来源");
        }
        if ("FIXED".equals(normalizedSource) && fixedAmount == null) {
            throw new IllegalArgumentException("固定金额来源必须填写固定金额");
        }
        List<ExternalDocumentDetail> safeDetails = details == null ? List.of() : List.copyOf(details);
        HashSet<String> lineNumbers = new HashSet<>();
        for (ExternalDocumentDetail detail : safeDetails) {
            if (detail == null || detail.lineNo() == null || detail.lineNo().isBlank()
                || !lineNumbers.add(detail.lineNo())) {
                throw new IllegalArgumentException("明细 line_no 不能为空且必须唯一");
            }
        }
        return switch (ExternalRuleAggregation.from(aggregation)) {
            case DOCUMENT -> List.of(new ExternalCalculatedAmount(
                "DOCUMENT", calculate(normalizedSource, documentAmount, taxAmount, fixedAmount),
                safeDetails.stream().map(ExternalDocumentDetail::lineNo).toList()
            ));
            case EACH_LINE -> safeDetails.stream()
                .map(detail -> new ExternalCalculatedAmount(
                    detail.lineNo(), lineAmount(normalizedSource, detail), List.of(detail.lineNo())
                ))
                .toList();
            case GROUP_BY_ITEM -> groupByItem(normalizedSource, groupBy, safeDetails);
        };
    }

    private List<ExternalCalculatedAmount> groupByItem(
        String source,
        String groupBy,
        List<ExternalDocumentDetail> details
    ) {
        String selectedField = normalizeGroupBy(groupBy);
        Map<String, BigDecimal> grouped = new LinkedHashMap<>();
        Map<String, List<String>> groupedLines = new LinkedHashMap<>();
        for (ExternalDocumentDetail detail : details) {
            String key = detailGroupValue(detail, selectedField);
            if (key == null || key.isBlank()) {
                throw new IllegalArgumentException("按分组聚合时 " + selectedField + " 不能为空");
            }
            grouped.merge(key, lineAmount(source, detail), BigDecimal::add);
            groupedLines.computeIfAbsent(key, ignored -> new ArrayList<>()).add(detail.lineNo());
        }
        List<ExternalCalculatedAmount> result = new ArrayList<>();
        grouped.forEach((key, amount) -> result.add(new ExternalCalculatedAmount(
            key, amount, groupedLines.getOrDefault(key, List.of())
        )));
        return List.copyOf(result);
    }

    private String normalizeGroupBy(String groupBy) {
        if (groupBy == null || groupBy.isBlank()) {
            throw new IllegalArgumentException("按分组聚合必须指定明细字段");
        }
        return switch (groupBy.trim()) {
            case "itemCode" -> "item_code";
            case "itemName" -> "item_name";
            default -> groupBy.trim();
        };
    }

    private String detailGroupValue(ExternalDocumentDetail detail, String field) {
        String value = switch (field) {
            case "item_code" -> detail.itemCode();
            case "item_name" -> detail.itemName();
            case "line_no" -> detail.lineNo();
            default -> customDetailField(detail, field);
        };
        return value == null ? null : value.trim();
    }

    /** 当前标准明细字段之外只从已解析的 custom_fields 容器读取，不能回退 item_code。 */
    private String customDetailField(ExternalDocumentDetail detail, String field) {
        Map<String, Object> fields = detail.customFields();
        if (fields != null && fields.containsKey(field)) {
            Object value = fields.get(field);
            return value == null ? null : value.toString();
        }
        throw new IllegalArgumentException("明细未提供已登记分组字段: " + field);
    }

    private BigDecimal lineAmount(String source, ExternalDocumentDetail detail) {
        return switch (normalizeSource(source)) {
            case "LINE_AMOUNT" -> detail.amount() == null ? multiply(detail) : detail.amount();
            case "QUANTITY_X_PRICE" -> multiply(detail);
            default -> throw new IllegalArgumentException("逐行或分组不支持的金额来源: " + source);
        };
    }

    private BigDecimal multiply(ExternalDocumentDetail detail) {
        if (detail.quantity() == null || detail.unitPrice() == null) {
            throw new IllegalArgumentException("数量乘单价要求 quantity 和 unit_price");
        }
        if (detail.quantity().scale() > 6 || detail.unitPrice().scale() > 6) {
            throw new IllegalArgumentException("数量和单价最多 6 位小数");
        }
        return detail.quantity().multiply(detail.unitPrice());
    }

    private String normalizeSource(String source) {
        if (source == null) throw new IllegalArgumentException("金额来源不能为空");
        return switch (source.trim()) {
            case "QUANTITY_TIMES_UNIT_PRICE" -> "QUANTITY_X_PRICE";
            default -> source.trim();
        };
    }
}
