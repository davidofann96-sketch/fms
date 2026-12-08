package com.fms.external;

import com.fms.common.exception.BusinessException;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.http.HttpStatus;

record ExternalReportQuery(
    int year,
    int startMonth,
    int endMonth,
    Set<String> subjectCodes,
    String dimensionCode,
    String dimensionValueCode,
    String format
) {
    static ExternalReportQuery parse(String periodStart, String periodEnd, String subjectCodes,
                                     String dimensionFilter, String format) {
        int[] start = parsePeriod(periodStart, "period_start");
        int[] end = parsePeriod(periodEnd, "period_end");
        if (start[0] != end[0]) {
            throw invalid("暂仅支持同一会计年度内查询");
        }
        if (start[1] > end[1]) {
            throw invalid("period_start 不能晚于 period_end");
        }
        String normalizedFormat = format == null || format.isBlank() ? "json" : format.trim().toLowerCase();
        if (!normalizedFormat.equals("json") && !normalizedFormat.equals("csv")) {
            throw invalid("format 仅支持 json 或 csv");
        }
        LinkedHashSet<String> subjects = new LinkedHashSet<>();
        if (subjectCodes != null && !subjectCodes.isBlank()) {
            for (String code : subjectCodes.split(",")) {
                if (code != null && !code.isBlank()) subjects.add(code.trim());
            }
        }
        String dimensionCode = "";
        String dimensionValueCode = "";
        if (dimensionFilter != null && !dimensionFilter.isBlank()) {
            try {
                com.fasterxml.jackson.databind.JsonNode node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(dimensionFilter);
                dimensionCode = text(node, "dimension_code", "dimensionCode");
                dimensionValueCode = text(node, "dimension_value", "dimensionValueCode");
            } catch (Exception exception) {
                throw invalid("dimension_filter 必须是合法 JSON");
            }
            if (dimensionCode.isBlank() || dimensionValueCode.isBlank()) {
                throw invalid("dimension_filter 必须同时包含 dimension_code 和 dimension_value");
            }
        }
        return new ExternalReportQuery(start[0], start[1], end[1], Set.copyOf(subjects), dimensionCode, dimensionValueCode, normalizedFormat);
    }

    String periodType() {
        if (startMonth == endMonth) return "MONTH";
        if (startMonth == 1 && endMonth == 3 || startMonth == 4 && endMonth == 6
            || startMonth == 7 && endMonth == 9 || startMonth == 10 && endMonth == 12) return "QUARTER";
        if (startMonth == 1 && endMonth == 6 || startMonth == 7 && endMonth == 12) return "HALF_YEAR";
        if (startMonth == 1 && endMonth == 12) return "YEAR";
        return "MONTH";
    }

    private static int[] parsePeriod(String value, String field) {
        if (value == null || !value.matches("\\d{6}")) throw invalid(field + " 必须是 YYYYMM");
        int year = Integer.parseInt(value.substring(0, 4));
        int month = Integer.parseInt(value.substring(4));
        if (year < 2000 || year > 2100 || month < 1 || month > 12) throw invalid(field + " 不是有效会计期间");
        return new int[] { year, month };
    }

    private static String text(com.fasterxml.jackson.databind.JsonNode node, String first, String second) {
        com.fasterxml.jackson.databind.JsonNode value = node == null ? null : node.get(first);
        if (value == null || value.isNull()) value = node == null ? null : node.get(second);
        return value == null || value.isNull() ? "" : value.asText().trim();
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(4841, message, HttpStatus.BAD_REQUEST);
    }
}
