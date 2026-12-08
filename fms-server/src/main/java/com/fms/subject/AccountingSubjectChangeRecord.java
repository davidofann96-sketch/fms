package com.fms.subject;

import java.time.Instant;

record AccountingSubjectChangeRecord(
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
    boolean enabled,
    String direction,
    String auxiliaryRule,
    String changeType,
    String changeSummary,
    String operator,
    String changeReason,
    Instant effectiveAt
) {
    AccountingSubjectChangeRecordResponse toResponse() {
        return new AccountingSubjectChangeRecordResponse(
            changeId,
            tenantCode,
            year,
            versionCode,
            subjectCode,
            subjectName,
            category,
            level,
            parentCode,
            leaf,
            enabled ? "启用" : "停用",
            direction,
            auxiliaryRule,
            changeType,
            changeSummary,
            operator,
            changeReason,
            effectiveAt.toString()
        );
    }
}
