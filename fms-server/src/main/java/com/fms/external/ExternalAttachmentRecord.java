package com.fms.external;

import java.time.Instant;

record ExternalAttachmentRecord(
    String attachmentId,
    String tenantCode,
    String sourceCode,
    String originalName,
    String safeName,
    String contentType,
    long size,
    String sha256,
    String objectKey,
    ExternalAttachmentStatus status,
    Instant uploadedAt,
    Long documentVersionId
) {
    ExternalAttachmentRecord withStatus(ExternalAttachmentStatus next) {
        return new ExternalAttachmentRecord(
            attachmentId, tenantCode, sourceCode, originalName, safeName, contentType,
            size, sha256, objectKey, next, uploadedAt, documentVersionId
        );
    }

    ExternalAttachmentRecord linked(long versionId) {
        return new ExternalAttachmentRecord(
            attachmentId, tenantCode, sourceCode, originalName, safeName, contentType,
            size, sha256, objectKey, ExternalAttachmentStatus.LINKED, uploadedAt, versionId
        );
    }
}
