package com.fms.subject;

import com.fasterxml.jackson.annotation.JsonInclude;

public record AccountingSubjectVersionResponse(
    String tenantCode,
    int year,
    String versionCode,
    String status,
    String effectiveYears,
    boolean autoReuse,
    int subjectCount,
    int changeCount,
    String latestChangeAt,
    String boundaryNote,
    @JsonInclude(JsonInclude.Include.NON_NULL) String copySourceRevision,
    @JsonInclude(JsonInclude.Include.ALWAYS) String lifecycleStatus,
    @JsonInclude(JsonInclude.Include.NON_NULL) String contentRevision
) {
    public AccountingSubjectVersionResponse(String tenantCode, int year, String versionCode, String status,
        String effectiveYears, boolean autoReuse, int subjectCount, int changeCount, String latestChangeAt,
        String boundaryNote, String copySourceRevision, String lifecycleStatus) {
        this(tenantCode, year, versionCode, status, effectiveYears, autoReuse, subjectCount, changeCount,
            latestChangeAt, boundaryNote, copySourceRevision, lifecycleStatus, null);
    }
    public AccountingSubjectVersionResponse(String tenantCode, int year, String versionCode, String status,
        String effectiveYears, boolean autoReuse, int subjectCount, int changeCount, String latestChangeAt,
        String boundaryNote, String copySourceRevision) {
        this(tenantCode, year, versionCode, status, effectiveYears, autoReuse, subjectCount, changeCount,
            latestChangeAt, boundaryNote, copySourceRevision, null);
    }
    AccountingSubjectVersionResponse withCopySourceRevision(String revision) {
        return new AccountingSubjectVersionResponse(tenantCode, year, versionCode, status, effectiveYears, autoReuse,
            subjectCount, changeCount, latestChangeAt, boundaryNote, revision, lifecycleStatus);
    }

    AccountingSubjectVersionResponse withBoundaryNote(String note) {
        return new AccountingSubjectVersionResponse(tenantCode, year, versionCode, status, effectiveYears, autoReuse,
            subjectCount, changeCount, latestChangeAt, note, copySourceRevision, lifecycleStatus);
    }
    AccountingSubjectVersionResponse withContentRevision(String revision) {
        return new AccountingSubjectVersionResponse(tenantCode, year, versionCode, status, effectiveYears, autoReuse,
            subjectCount, changeCount, latestChangeAt, boundaryNote, copySourceRevision, lifecycleStatus, revision);
    }
}
