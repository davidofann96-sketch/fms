package com.fms.external;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

interface ExternalRequestEventRepository {
    ExternalRequestEvent insertAttempt(ExternalRequestAttempt attempt);

    /**
     * Atomically claims a request id when the backing store supports it.
     * A caller that did not create the row must inspect the returned event
     * instead of executing the business command a second time.
     */
    default AttemptClaim claimAttempt(ExternalRequestAttempt attempt) {
        synchronized (this) {
            Optional<ExternalRequestEvent> existing = findByRequestId(attempt.requestId());
            if (existing.isPresent()) return new AttemptClaim(existing.get(), false);
            return new AttemptClaim(insertAttempt(attempt), true);
        }
    }

    Optional<ExternalRequestEvent> findByRequestId(String requestId);

    /**
     * Locks an existing request event for the current transaction when the
     * backing store supports row locks. This serializes retries of a recorded
     * technical failure so the second caller can reuse the first result.
     */
    default Optional<ExternalRequestEvent> findByRequestIdForUpdate(String requestId) {
        return findByRequestId(requestId);
    }

    Optional<ExternalRequestEvent> findById(long id);

    /** Returns the request history for one tenant/source/document identity. */
    default List<ExternalRequestEvent> findByDocument(
        String tenantCode,
        String sourceCode,
        String sourceNo
    ) {
        return List.of();
    }

    List<ExternalRequestEvent> findChangesAfter(
        String tenantCode,
        String sourceCode,
        long cursor,
        int limit
    );

    List<ExternalRequestEvent> findRejected(String tenantCode, int limit);

    void saveResponse(long id, String outcome, String responseJson, String errorCode);

    record ExternalRequestAttempt(
        String requestId,
        String tenantCode,
        String sourceCode,
        String sourceNo,
        int sourceVersion,
        String action,
        String bodySha256,
        byte[] encryptedBody
    ) {
        public ExternalRequestAttempt {
            encryptedBody = encryptedBody.clone();
        }

        @Override
        public byte[] encryptedBody() {
            return encryptedBody.clone();
        }
    }

    record AttemptClaim(ExternalRequestEvent event, boolean claimed) {
    }

    record ExternalRequestEvent(
        long id,
        String requestId,
        String tenantCode,
        String sourceCode,
        String sourceNo,
        int sourceVersion,
        String action,
        String bodySha256,
        byte[] encryptedBody,
        String outcome,
        String responseJson,
        String errorCode,
        LocalDateTime createTime
    ) {
        public ExternalRequestEvent {
            encryptedBody = encryptedBody.clone();
        }

        @Override
        public byte[] encryptedBody() {
            return encryptedBody.clone();
        }
    }
}
