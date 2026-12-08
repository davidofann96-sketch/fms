package com.fms.subject;

import java.time.Instant;

record AccountingSubjectVersionConfig(
    String tenantCode,
    int year,
    String versionCode,
    String status,
    String effectiveYears,
    boolean autoReuse,
    Instant createdAt,
    String lifecycleStatus
) {
    static final String DRAFT = "DRAFT";
    static final String ACTIVE = "ACTIVE";
    static final String ARCHIVED = "ARCHIVED";

    AccountingSubjectVersionConfig(String tenantCode, int year, String versionCode, String status,
        String effectiveYears, boolean autoReuse, Instant createdAt) {
        this(tenantCode, year, versionCode, status, effectiveYears, autoReuse, createdAt, null);
    }

    AccountingSubjectVersionConfig enabled() {
        return new AccountingSubjectVersionConfig(tenantCode, year, versionCode, "启用", effectiveYears, autoReuse, createdAt, ACTIVE);
    }

    AccountingSubjectVersionConfig disabled() {
        return new AccountingSubjectVersionConfig(tenantCode, year, versionCode, "停用", effectiveYears, autoReuse, createdAt,
            lifecycleStatus);
    }
}
