package com.fms.external;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("external-in-memory")
class InMemoryExternalAttachmentRepository implements ExternalAttachmentRepository {
    private final ConcurrentHashMap<String, ExternalAttachmentRecord> records = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CleanupState> cleanupStates = new ConcurrentHashMap<>();

    @Override
    public synchronized ExternalAttachmentRecord save(ExternalAttachmentRecord record) {
        records.put(record.attachmentId(), record);
        cleanupStates.computeIfAbsent(record.attachmentId(), ignored -> new CleanupState());
        return record;
    }

    @Override
    public Optional<ExternalAttachmentRecord> find(String attachmentId) {
        return Optional.ofNullable(records.get(attachmentId));
    }

    @Override
    public List<ExternalAttachmentRecord> findUnlinkedBefore(Instant cutoff) {
        return records.values().stream()
            .filter(item -> item.documentVersionId() == null && !item.uploadedAt().isAfter(cutoff))
            .toList();
    }

    @Override
    public synchronized boolean claimForCleanup(
        String attachmentId, Instant cutoff, Instant now, Instant leaseUntil
    ) {
        ExternalAttachmentRecord record = records.get(attachmentId);
        if (record == null || record.documentVersionId() != null || record.uploadedAt().isAfter(cutoff)) return false;
        CleanupState state = cleanupStates.computeIfAbsent(attachmentId, ignored -> new CleanupState());
        if (!state.claimableAt(now)) return false;
        state.status = CleanupStatus.CLAIMED;
        state.leaseUntil = leaseUntil;
        state.nextAttemptAt = null;
        return true;
    }

    @Override
    public synchronized void markCleanupFailure(String attachmentId, Instant nextAttemptAt, String safeFailureCode) {
        CleanupState state = cleanupStates.get(attachmentId);
        if (state == null || state.status != CleanupStatus.CLAIMED) return;
        state.status = CleanupStatus.RETRY;
        state.leaseUntil = null;
        state.nextAttemptAt = nextAttemptAt;
        state.lastError = safeFailureCode;
    }

    @Override
    public synchronized boolean deleteIfUnlinked(String attachmentId) {
        ExternalAttachmentRecord record = records.get(attachmentId);
        CleanupState state = cleanupStates.get(attachmentId);
        if (record == null || record.documentVersionId() != null
            || state == null || state.status != CleanupStatus.CLAIMED) {
            return false;
        }
        records.remove(attachmentId);
        cleanupStates.remove(attachmentId);
        return true;
    }

    @Override
    public synchronized boolean linkIfAvailable(String attachmentId, long documentVersionId) {
        ExternalAttachmentRecord record = records.get(attachmentId);
        CleanupState state = cleanupStates.get(attachmentId);
        if (record == null || record.documentVersionId() != null
            || record.status() != ExternalAttachmentStatus.AVAILABLE
            || state == null || state.status != CleanupStatus.PENDING) {
            return false;
        }
        records.put(attachmentId, record.linked(documentVersionId));
        return true;
    }

    @Override
    public synchronized void delete(String attachmentId) {
        records.remove(attachmentId);
        cleanupStates.remove(attachmentId);
    }

    private enum CleanupStatus {
        PENDING,
        CLAIMED,
        RETRY
    }

    private static final class CleanupState {
        private CleanupStatus status = CleanupStatus.PENDING;
        private Instant leaseUntil;
        private Instant nextAttemptAt;
        private String lastError;

        private boolean claimableAt(Instant now) {
            return switch (status) {
                case PENDING -> true;
                case RETRY -> nextAttemptAt == null || !nextAttemptAt.isAfter(now);
                case CLAIMED -> leaseUntil != null && !leaseUntil.isAfter(now);
            };
        }
    }
}
