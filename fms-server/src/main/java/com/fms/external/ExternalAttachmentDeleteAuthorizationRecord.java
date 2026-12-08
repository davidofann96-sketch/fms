package com.fms.external;

import java.time.Instant;

/** Immutable, non-secret authorization envelope for one RESET/DELETE operation. */
record ExternalAttachmentDeleteAuthorizationRecord(
    Long id,
    String operationId,
    String operationType,
    long tenantId,
    String tenantCode,
    String fenceKey,
    String archiveSha256,
    String archiveStateDigest,
    String attachmentManifestSha256,
    String envelopeSha256,
    int attachmentCount,
    Instant createdAt
) {}
