package com.fms.auxiliary;

import java.time.Instant;
import java.util.List;

public record AuxiliaryRuleRecord(
    long id,
    String tenantCode,
    String versionCode,
    String ruleName,
    String subjectScope,
    List<String> dimTypes,
    String required,
    boolean allowMulti,
    List<String> applicableBusinesses,
    String status,
    String sourceType,
    String sourceTemplateCode,
    String sourceTemplateVersion,
    Instant generatedAtUtc,
    Long generatedByUserId,
    Instant updatedAt
) {
    public AuxiliaryRuleRecord(
        long id,
        String tenantCode,
        String versionCode,
        String ruleName,
        String subjectScope,
        List<String> dimTypes,
        String required,
        boolean allowMulti,
        List<String> applicableBusinesses,
        String status,
        String sourceType,
        String sourceTemplateCode,
        Instant updatedAt
    ) {
        this(
            id,
            tenantCode,
            versionCode,
            ruleName,
            subjectScope,
            dimTypes,
            required,
            allowMulti,
            applicableBusinesses,
            status,
            sourceType,
            sourceTemplateCode,
            null,
            null,
            null,
            updatedAt
        );
    }

    public AuxiliaryRuleResponse toResponse() {
        return new AuxiliaryRuleResponse(
            id,
            tenantCode,
            versionCode,
            ruleName,
            subjectScope,
            dimTypes,
            required,
            allowMulti,
            applicableBusinesses,
            status,
            sourceType,
            sourceTemplateCode,
            updatedAt
        );
    }

    public AuxiliaryRuleRecord withId(long nextId) {
        return new AuxiliaryRuleRecord(
            nextId,
            tenantCode,
            versionCode,
            ruleName,
            subjectScope,
            dimTypes,
            required,
            allowMulti,
            applicableBusinesses,
            status,
            sourceType,
            sourceTemplateCode,
            sourceTemplateVersion,
            generatedAtUtc,
            generatedByUserId,
            updatedAt
        );
    }

    public AuxiliaryRuleRecord withStatus(String nextStatus) {
        return withStatus(nextStatus, Instant.now());
    }

    AuxiliaryRuleRecord withStatus(String nextStatus, Instant updatedAt) {
        return new AuxiliaryRuleRecord(
            id,
            tenantCode,
            versionCode,
            ruleName,
            subjectScope,
            dimTypes,
            required,
            allowMulti,
            applicableBusinesses,
            nextStatus,
            sourceType,
            sourceTemplateCode,
            sourceTemplateVersion,
            generatedAtUtc,
            generatedByUserId,
            updatedAt
        );
    }
}
