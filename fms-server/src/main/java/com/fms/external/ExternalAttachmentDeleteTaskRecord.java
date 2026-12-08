package com.fms.external;

import java.time.Instant;

record ExternalAttachmentDeleteTaskRecord(
    Long id,
    String taskType,
    String tenantCode,
    long tenantId,
    String fenceKey,
    String attachmentId,
    String sourceCode,
    String objectKey,
    long fileSize,
    String sha256,
    String objectVersion,
    String objectMetadataDigest,
    String operationId,
    String operationType,
    Long authorizationId,
    Long authorizationItemId,
    String status,
    int attempts,
    Instant nextAttemptAt,
    Instant leaseUntil,
    String claimToken,
    String lastError,
    Instant createdAt,
    Instant completedAt
) {
    /**
     * Legacy orphan-cleanup constructor.  Existing callers that only know the
     * old task columns intentionally produce an orphan task; lifecycle tasks
     * must use the full constructor so they cannot accidentally bypass the
     * authorization envelope.
     */
    ExternalAttachmentDeleteTaskRecord(
        Long id,
        String tenantCode,
        String attachmentId,
        String sourceCode,
        String objectKey,
        long fileSize,
        String sha256,
        String status,
        int attempts,
        Instant nextAttemptAt,
        Instant leaseUntil,
        String claimToken,
        String lastError,
        Instant createdAt,
        Instant completedAt
    ) {
        this(
            id, "ORPHAN_CLEANUP", tenantCode, 0L,
            tenantCode == null ? "" : "tenant:" + tenantCode,
            attachmentId, sourceCode, objectKey, fileSize, sha256,
            "", "", null, null, null, null,
            status, attempts, nextAttemptAt, leaseUntil, claimToken,
            lastError, createdAt, completedAt
        );
    }

    boolean lifecycleTask() {
        return "LIFECYCLE_ATTACHMENT".equals(taskType);
    }

    boolean orphanCleanupTask() {
        return taskType == null || "ORPHAN_CLEANUP".equals(taskType);
    }
}
