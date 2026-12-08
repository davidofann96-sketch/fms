package com.fms.external;

import java.time.Instant;

record ExternalAttachmentResponse(
    String attachmentId,
    String originalName,
    String contentType,
    long size,
    String sha256,
    ExternalAttachmentStatus status,
    Instant uploadedAt,
    Long documentVersionId
) {
    static ExternalAttachmentResponse from(ExternalAttachmentRecord record) {
        return new ExternalAttachmentResponse(
            record.attachmentId(), record.originalName(), record.contentType(), record.size(),
            record.sha256(), record.status(), record.uploadedAt(), record.documentVersionId()
        );
    }
}
