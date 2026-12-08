package com.fms.external;

import java.time.LocalDateTime;
import java.util.List;

record ExternalDocumentRecord(
    long documentId, String tenantCode, String source, String sourceNo, int sourceVersion, long voucherId,
    String status, boolean manualModified, LocalDateTime createdAt, LocalDateTime updatedAt,
    List<ExternalDocumentDetail> details, List<ExternalDocumentDimension> dimensions, List<ExternalDocumentAttachment> attachments
) {
    ExternalDocumentRecord(
        long documentId, String tenantCode, String source, String sourceNo, int sourceVersion, long voucherId,
        String status, boolean manualModified, LocalDateTime createdAt, LocalDateTime updatedAt
    ) {
        this(documentId, tenantCode, source, sourceNo, sourceVersion, voucherId, status, manualModified, createdAt, updatedAt, List.of(), List.of(), List.of());
    }
    public ExternalDocumentRecord {
        details = details == null ? List.of() : List.copyOf(details);
        dimensions = dimensions == null ? List.of() : List.copyOf(dimensions);
        attachments = attachments == null ? List.of() : List.copyOf(attachments);
    }
    ExternalDocumentRecord withVersionAndStatus(int nextVersion, String nextStatus) {
        return new ExternalDocumentRecord(documentId, tenantCode, source, sourceNo, nextVersion, voucherId, nextStatus, manualModified, createdAt, LocalDateTime.now(), details, dimensions, attachments);
    }

    ExternalDocumentRecord withVoucherVersionAndStatus(long nextVoucherId, int nextVersion, String nextStatus) {
        return new ExternalDocumentRecord(documentId, tenantCode, source, sourceNo, nextVersion, nextVoucherId, nextStatus, manualModified, createdAt, LocalDateTime.now(), details, dimensions, attachments);
    }

    ExternalDocumentRecord withPayload(List<ExternalDocumentDetail> nextDetails, List<ExternalDocumentDimension> nextDimensions, List<ExternalDocumentAttachment> nextAttachments) {
        return new ExternalDocumentRecord(documentId, tenantCode, source, sourceNo, sourceVersion, voucherId, status, manualModified, createdAt, LocalDateTime.now(), nextDetails, nextDimensions, nextAttachments);
    }

    ExternalDocumentRecord markedManualModified() { return new ExternalDocumentRecord(documentId, tenantCode, source, sourceNo, sourceVersion, voucherId, status, true, createdAt, LocalDateTime.now(), details, dimensions, attachments); }
}
