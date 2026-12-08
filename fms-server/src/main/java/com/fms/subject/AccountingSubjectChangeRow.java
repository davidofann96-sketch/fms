package com.fms.subject;

import java.time.Instant;
import java.time.format.DateTimeParseException;

record AccountingSubjectChangeRow(
    long changeId,
    int year,
    String versionCode,
    String subjectCode,
    String subjectName,
    String category,
    int level,
    String parentCode,
    Integer leaf,
    Integer enabled,
    String direction,
    String auxiliaryRule,
    String changeType,
    String changeSummary,
    String operatorIdentifier,
    String changeReason,
    String effectiveAtIso
) {
    AccountingSubjectChangeRecord toRecord(String tenantCode) {
        boolean checkedLeaf = AccountingSubjectRow.decodeBooleanFlag("科目变更末级", leaf);
        boolean checkedEnabled = AccountingSubjectRow.decodeBooleanFlag("科目变更启用", enabled);
        try {
            return new AccountingSubjectChangeRecord(changeId, tenantCode, year, versionCode, subjectCode,
                subjectName, category, level, parentCode, checkedLeaf, checkedEnabled, direction, auxiliaryRule, changeType,
                changeSummary, operatorIdentifier, changeReason, Instant.parse(effectiveAtIso));
        } catch (DateTimeParseException | NullPointerException failure) {
            throw new IllegalStateException("科目变更原始生效时刻格式无效", failure);
        }
    }
}
