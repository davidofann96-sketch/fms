package com.fms.external;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

interface ExternalAttachmentRepository {
    ExternalAttachmentRecord save(ExternalAttachmentRecord record);
    Optional<ExternalAttachmentRecord> find(String attachmentId);
    default List<ExternalAttachmentRecord> findByDocumentId(long documentId) { return List.of(); }
    List<ExternalAttachmentRecord> findUnlinkedBefore(Instant cutoff);
    boolean claimForCleanup(String attachmentId, Instant cutoff, Instant now, Instant leaseUntil);
    void markCleanupFailure(String attachmentId, Instant nextAttemptAt, String safeFailureCode);
    boolean deleteIfUnlinked(String attachmentId);
    boolean linkIfAvailable(String attachmentId, long documentVersionId);
    void delete(String attachmentId);
}
