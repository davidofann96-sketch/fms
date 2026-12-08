package com.fms.subject;

import java.util.List;

public record AccountingSubjectReferenceResponse(
    String tenantCode,
    int year,
    String subjectCode,
    String subjectName,
    boolean hasReferences,
    List<AccountingSubjectReferenceItemResponse> references,
    String conclusion
) {
}
