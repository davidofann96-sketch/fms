package com.fms.external;

import com.fasterxml.jackson.annotation.JsonProperty;

record ExternalDocumentFieldDefinition(
    String name,
    ExternalDocumentFieldType type,
    boolean required,
    Integer maxLength,
    Integer precision,
    Integer scale,
    @JsonProperty("scope") ExternalDocumentFieldScope scope
) {
    ExternalDocumentFieldDefinition(
        String name,
        ExternalDocumentFieldType type,
        boolean required,
        Integer maxLength,
        Integer precision,
        Integer scale
    ) {
        this(name, type, required, maxLength, precision, scale, ExternalDocumentFieldScope.HEADER);
    }

    /** 兼容以作用域作为第四个参数的内部调用方。 */
    ExternalDocumentFieldDefinition(
        String name,
        ExternalDocumentFieldType type,
        boolean required,
        ExternalDocumentFieldScope scope,
        Integer maxLength,
        Integer precision,
        Integer scale
    ) {
        this(name, type, required, maxLength, precision, scale, scope);
    }

    ExternalDocumentFieldDefinition {
        name = name == null ? "" : name.trim();
        scope = scope == null ? ExternalDocumentFieldScope.HEADER : scope;
    }
}
