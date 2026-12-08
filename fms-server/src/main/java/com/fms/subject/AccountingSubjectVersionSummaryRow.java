package com.fms.subject;

import com.fms.tenant.TenantLifecycleFenceException;
import java.time.Instant;
import java.time.format.DateTimeParseException;

record AccountingSubjectVersionSummaryRow(
    int year,
    String versionCode,
    String status,
    String effectiveYears,
    String originalYearCreatedAtIso,
    Integer activeYear,
    Integer autoReuse,
    int originYear,
    String originalCreatedAtIso,
    String lifecycleStatus
) {
    AccountingSubjectVersionConfig toConfig(String tenantCode, int requestedYear) {
        if (year != requestedYear || versionCode == null || versionCode.isBlank()
            || originYear < 1 || autoReuse == null || (autoReuse != 0 && autoReuse != 1)) {
            throw new TenantLifecycleFenceException("科目版本身份或年度关系数据无效");
        }
        boolean enabled = "启用".equals(status);
        if (!(enabled ? Integer.valueOf(year).equals(activeYear) : "停用".equals(status) && activeYear == null)) {
            throw new TenantLifecycleFenceException("科目年度状态与启用关系不一致");
        }
        if (lifecycleStatus != null && !java.util.Set.of(AccountingSubjectVersionConfig.DRAFT,
            AccountingSubjectVersionConfig.ACTIVE, AccountingSubjectVersionConfig.ARCHIVED).contains(lifecycleStatus)) {
            throw new IllegalStateException("科目逻辑版本生命周期无效");
        }
        parseInstant(originalCreatedAtIso, "逻辑版本原始创建时刻");
        Instant createdAt = parseInstant(originalYearCreatedAtIso, "年度关系原始创建时刻");
        return new AccountingSubjectVersionConfig(tenantCode, year, versionCode, status, effectiveYears,
            autoReuse == 1, createdAt, lifecycleStatus);
    }

    private static Instant parseInstant(String value, String field) {
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException | NullPointerException failure) {
            throw new IllegalStateException(field + "格式无效", failure);
        }
    }
}
