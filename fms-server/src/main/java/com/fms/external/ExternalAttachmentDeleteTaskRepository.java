package com.fms.external;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

interface ExternalAttachmentDeleteTaskRepository {
    void enqueue(ExternalAttachmentDeleteTaskRecord task);

    List<ExternalAttachmentDeleteTaskRecord> findDue(String tenantCode, Instant now, int limit);

    /** Re-read and lock one candidate inside the worker's short database transaction. */
    Optional<ExternalAttachmentDeleteTaskRecord> findForUpdate(long taskId);

    boolean claim(long taskId, String claimToken, Instant now, Instant leaseUntil);

    boolean markDone(long taskId, String claimToken, Instant completedAt);

    boolean markRetry(long taskId, String claimToken, Instant nextAttemptAt, String safeErrorCode);

    boolean markBlocked(long taskId, String claimToken, String safeErrorCode);

    /** Block an invalid task without first claiming it; required for fail-closed scope checks. */
    default boolean markBlockedWithoutClaim(long taskId, String safeErrorCode) {
        return false;
    }

    Optional<ExternalAttachmentDeleteTaskRecord> find(long taskId);
}
