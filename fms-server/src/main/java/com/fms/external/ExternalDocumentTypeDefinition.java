package com.fms.external;

import java.util.List;

record ExternalDocumentTypeDefinition(
    String code,
    int schemaVersion,
    boolean systemTemplate,
    List<ExternalDocumentFieldDefinition> fields,
    String name,
    String accountingImpact
) {
    ExternalDocumentTypeDefinition(
        String code,
        int schemaVersion,
        boolean systemTemplate,
        List<ExternalDocumentFieldDefinition> fields
    ) {
        // 保留早期内部调用方的兼容构造；对外新建类型必须通过命令明确会计影响。
        this(code, schemaVersion, systemTemplate, fields, code, "VOUCHER_SOURCE");
    }

    ExternalDocumentTypeDefinition {
        fields = fields == null ? List.of() : List.copyOf(fields);
        name = name == null || name.isBlank() ? code : name.trim();
        accountingImpact = accountingImpact == null || accountingImpact.isBlank()
            ? (systemTemplate ? "VOUCHER_SOURCE" : "REFERENCE_ONLY")
            : accountingImpact.trim().toUpperCase(java.util.Locale.ROOT);
    }
}
