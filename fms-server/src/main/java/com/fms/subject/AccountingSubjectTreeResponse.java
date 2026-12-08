package com.fms.subject;

import java.util.List;

public record AccountingSubjectTreeResponse(
    String tenantCode,
    int year,
    String versionCode,
    List<AccountingSubjectResponse> subjects,
    VersionRelation versionRelation,
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    String contentRevision
) {
    public AccountingSubjectTreeResponse(String tenantCode, int year, String versionCode,
        List<AccountingSubjectResponse> subjects, VersionRelation versionRelation) {
        this(tenantCode, year, versionCode, subjects, versionRelation, null);
    }

    public AccountingSubjectTreeResponse(String tenantCode, int year, String versionCode,
        List<AccountingSubjectResponse> subjects) {
        this(tenantCode, year, versionCode, subjects, null);
    }

    public record VersionRelation(int year, String versionCode, String status, String effectiveYears,
        Integer originYear, String originalCreatedAt, String yearRelationCreatedAt) {}
}
