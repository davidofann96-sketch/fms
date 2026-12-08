package com.fms.external;

import java.time.LocalDateTime;

public record ExternalCodeMapping(
    long mappingId, String tenantCode, String source, String dimensionType, String externalCode,
    String externalName, long targetValueId, LocalDateTime updatedAt, String matchMethod, LocalDateTime createdAt,
    String status, int referenceCount, String suggestionReason, String confirmedBy, LocalDateTime confirmedAt
) {
    public ExternalCodeMapping {
        matchMethod = matchMethod == null || matchMethod.isBlank() ? "手动创建" : matchMethod;
        createdAt = createdAt == null ? updatedAt : createdAt;
        status = status == null || status.isBlank() ? "ACTIVE" : status;
        referenceCount = Math.max(referenceCount, 0);
        suggestionReason = suggestionReason == null ? "" : suggestionReason;
    }

    public ExternalCodeMapping(long mappingId, String tenantCode, String source, String dimensionType, String externalCode,
                               String externalName, long targetValueId, LocalDateTime updatedAt) {
        this(mappingId, tenantCode, source, dimensionType, externalCode, externalName, targetValueId, updatedAt,
            "手动创建", updatedAt, "ACTIVE", 0, "", null, null);
    }

    public ExternalCodeMapping(long mappingId, String tenantCode, String source, String dimensionType, String externalCode,
                               String externalName, long targetValueId, LocalDateTime updatedAt, String matchMethod,
                               LocalDateTime createdAt) {
        this(mappingId, tenantCode, source, dimensionType, externalCode, externalName, targetValueId, updatedAt,
            matchMethod, createdAt, "ACTIVE", 0, "", null, null);
    }

    static ExternalCodeMapping pendingSuggestion(
        long mappingId, String tenantCode, String source, String dimensionType, String externalCode,
        String externalName, long targetValueId, String matchMethod, String suggestionReason, LocalDateTime now
    ) {
        return new ExternalCodeMapping(
            mappingId, tenantCode, source, dimensionType, externalCode, externalName, targetValueId,
            now, matchMethod, now, "PENDING_CONFIRMATION", 0, suggestionReason, null, null
        );
    }

    ExternalCodeMapping withStatus(String nextStatus) {
        return new ExternalCodeMapping(
            mappingId, tenantCode, source, dimensionType, externalCode, externalName, targetValueId,
            LocalDateTime.now(), matchMethod, createdAt, nextStatus, referenceCount, suggestionReason,
            confirmedBy, confirmedAt
        );
    }

    ExternalCodeMapping withReferenceCount(int nextReferenceCount) {
        return new ExternalCodeMapping(
            mappingId, tenantCode, source, dimensionType, externalCode, externalName, targetValueId,
            updatedAt, matchMethod, createdAt, status, nextReferenceCount, suggestionReason, confirmedBy, confirmedAt
        );
    }
}
