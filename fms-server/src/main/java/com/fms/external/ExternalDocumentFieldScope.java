package com.fms.external;

import com.fasterxml.jackson.annotation.JsonCreator;
import java.util.Locale;

/** 字段所在的业务区域；旧字段模型缺少 scope 时按单据头兼容。 */
public enum ExternalDocumentFieldScope {
    HEADER,
    LINE;

    @JsonCreator
    public static ExternalDocumentFieldScope from(String value) {
        if (value == null || value.isBlank()) return HEADER;
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("字段作用域只能是 HEADER 或 LINE", exception);
        }
    }
}
