package com.fms.subject;

public record AccountingSubjectChangeRecordResponse(
    long changeId,
    String tenantCode,
    int year,
    String versionCode,
    String subjectCode,
    String subjectName,
    String category,
    int level,
    String parentCode,
    boolean leaf,
    String status,
    String direction,
    String auxiliaryRule,
    String changeType,
    String changeSummary,
    String operator,
    String changeReason,
    String effectiveAt
) {
}
