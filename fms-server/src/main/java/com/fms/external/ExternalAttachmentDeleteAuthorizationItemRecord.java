package com.fms.external;

import java.time.Instant;

/** One immutable object condition authorized by a lifecycle envelope. */
record ExternalAttachmentDeleteAuthorizationItemRecord(
    Long id,
    long authorizationId,
    long tenantId,
    String tenantCode,
    String sourceCode,
    String attachmentId,
    String objectKey,
    long fileSize,
    String sha256,
    String objectVersion,
    String objectMetadataDigest,
    Instant createdAt
) {}
