package com.fms.subject;

public record AccountingSubjectReferenceItemResponse(
    String moduleName,
    String referenceType,
    String status,
    String impact,
    String handlingSuggestion
) {
}
