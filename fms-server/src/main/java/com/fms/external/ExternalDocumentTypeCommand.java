package com.fms.external;

import java.util.List;

record ExternalDocumentTypeCommand(
    String code,
    String name,
    int schemaVersion,
    String accountingImpact,
    List<ExternalDocumentFieldDefinition> fields
) {
    ExternalDocumentTypeCommand(
        String code,
        String name,
        int schemaVersion,
        List<ExternalDocumentFieldDefinition> fields
    ) {
        this(code, name, schemaVersion, null, fields);
    }
}
