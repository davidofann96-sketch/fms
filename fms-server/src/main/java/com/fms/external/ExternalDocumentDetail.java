package com.fms.external;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public record ExternalDocumentDetail(
    @JsonProperty("line_no") String lineNo,
    @JsonProperty("item_code") String itemCode,
    @JsonProperty("item_name") String itemName,
    BigDecimal quantity,
    @JsonProperty("unit_price") BigDecimal unitPrice,
    BigDecimal amount,
    @JsonProperty("custom_fields") Map<String, Object> customFields
) {
    public ExternalDocumentDetail(
        String lineNo,
        String itemCode,
        String itemName,
        BigDecimal quantity,
        BigDecimal unitPrice,
        BigDecimal amount
    ) {
        this(lineNo, itemCode, itemName, quantity, unitPrice, amount, Map.of());
    }

    public ExternalDocumentDetail(String itemCode, String itemName, BigDecimal quantity, BigDecimal unitPrice) {
        this(itemCode, itemCode, itemName, quantity, unitPrice, null, Map.of());
    }

    public ExternalDocumentDetail {
        customFields = customFields == null || customFields.isEmpty()
            ? Map.of()
            : Collections.unmodifiableMap(new LinkedHashMap<>(customFields));
    }
}
