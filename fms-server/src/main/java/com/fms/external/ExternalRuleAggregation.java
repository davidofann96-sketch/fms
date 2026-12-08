package com.fms.external;

import com.fasterxml.jackson.annotation.JsonCreator;
import java.util.Locale;

/** 规则分录的唯一聚合语义；旧页面值只在边界处转换为正式值。 */
public enum ExternalRuleAggregation {
    DOCUMENT,
    EACH_LINE,
    GROUP_BY_ITEM;

    @JsonCreator
    public static ExternalRuleAggregation from(String value) {
        if (value == null || value.isBlank()) return DOCUMENT;
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "DOCUMENT" -> DOCUMENT;
            case "EACH_LINE", "LINE" -> EACH_LINE;
            case "GROUP_BY_ITEM", "GROUP" -> GROUP_BY_ITEM;
            default -> throw new IllegalArgumentException("不支持的聚合方式: " + value);
        };
    }
}
