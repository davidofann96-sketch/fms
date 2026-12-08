package com.fms.subject;

import java.util.Set;

public record AccountingSubjectResponse(
    String tenantCode,
    int year,
    String versionCode,
    String subjectCode,
    String parentCode,
    String subjectName,
    String category,
    String direction,
    int level,
    boolean enabled,
    String source,
    boolean leaf,
    String remark,
    Set<String> usedBy,
    String subjectId,
    String stableSubjectId,
    String inheritedFromSubjectId,
    String inheritedFromRevision,
    String contentRevision,
    Boolean hasAuxiliaryRule,
    String sourceTemplateCode,
    String sourceTemplateVersion,
    java.time.Instant generatedAtUtc,
    String generatedByUserId
) {
    public AccountingSubjectResponse(String tenantCode, int year, String versionCode, String subjectCode,
        String parentCode, String subjectName, String category, String direction, int level, boolean enabled,
        String source, boolean leaf, String remark, Set<String> usedBy, String subjectId, String stableSubjectId,
        String inheritedFromSubjectId, String inheritedFromRevision, String contentRevision) {
        this(tenantCode, year, versionCode, subjectCode, parentCode, subjectName, category, direction, level,
            enabled, source, leaf, remark, usedBy, subjectId, stableSubjectId, inheritedFromSubjectId,
            inheritedFromRevision, contentRevision, null, null, null, null, null);
    }

    static AccountingSubjectResponse fromView(AccountingSubjectRecord subject, Boolean hasAuxiliaryRule) {
        var row = subject.toResponse();
        return new AccountingSubjectResponse(row.tenantCode(), row.year(), row.versionCode(), row.subjectCode(),
            row.parentCode(), row.subjectName(), row.category(), row.direction(), row.level(), row.enabled(),
            row.source(), row.leaf(), row.remark(), row.usedBy(), row.subjectId(), row.stableSubjectId(),
            row.inheritedFromSubjectId(), row.inheritedFromRevision(), row.contentRevision(), hasAuxiliaryRule,
            subject.sourceTemplateCode(), subject.sourceTemplateVersion(),
            subject.generatedAtUtc() == null ? null : subject.generatedAtUtc().toInstant(java.time.ZoneOffset.UTC),
            subject.generatedByUserId() == null ? null : subject.generatedByUserId().toString());
    }

    public AccountingSubjectResponse(String tenantCode, int year, String versionCode, String subjectCode, String parentCode,
        String subjectName, String category, String direction, int level, boolean enabled, String source, boolean leaf,
        String remark, Set<String> usedBy) {
        this(tenantCode, year, versionCode, subjectCode, parentCode, subjectName, category, direction, level, enabled,
            source, leaf, remark, usedBy, null, null, null, null, null);
    }
}
