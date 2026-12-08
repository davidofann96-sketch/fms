package com.fms.external;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("external-in-memory")
class InMemoryExternalAttachmentDeleteTaskRepository implements ExternalAttachmentDeleteTaskRepository {
    private final AtomicLong sequence = new AtomicLong();
    private final ConcurrentHashMap<Long, ExternalAttachmentDeleteTaskRecord> records = new ConcurrentHashMap<>();

    @Override
    public synchronized void enqueue(ExternalAttachmentDeleteTaskRecord task) {
        if (records.values().stream().anyMatch(item -> item.attachmentId().equals(task.attachmentId()))) return;
        long id = task.id() == null ? sequence.incrementAndGet() : task.id();
        records.put(id, new ExternalAttachmentDeleteTaskRecord(
            id, task.taskType(), task.tenantCode(), task.tenantId(), task.fenceKey(), task.attachmentId(),
            task.sourceCode(), task.objectKey(), task.fileSize(), task.sha256(), task.objectVersion(),
            task.objectMetadataDigest(), task.operationId(), task.operationType(), task.authorizationId(),
            task.authorizationItemId(), "PENDING", 0, null, null, null, null, task.createdAt(), null
        ));
    }

    @Override
    public synchronized List<ExternalAttachmentDeleteTaskRecord> findDue(String tenantCode, Instant now, int limit) {
        return records.values().stream()
            .filter(item -> tenantCode == null || tenantCode.equals(item.tenantCode()))
            .filter(item -> isDue(item, now))
            .sorted(Comparator.comparing(ExternalAttachmentDeleteTaskRecord::id))
            .limit(limit)
            .toList();
    }

    @Override
    public synchronized Optional<ExternalAttachmentDeleteTaskRecord> findForUpdate(long taskId) {
        return Optional.ofNullable(records.get(taskId));
    }

    @Override
    public synchronized boolean claim(long taskId, String claimToken, Instant now, Instant leaseUntil) {
        ExternalAttachmentDeleteTaskRecord task = records.get(taskId);
        if (claimToken == null || claimToken.isBlank() || task == null || !isDue(task, now) ||
            records.values().stream().anyMatch(item -> claimToken.equals(item.claimToken()))) return false;
        records.put(taskId, new ExternalAttachmentDeleteTaskRecord(
            task.id(), task.taskType(), task.tenantCode(), task.tenantId(), task.fenceKey(), task.attachmentId(),
            task.sourceCode(), task.objectKey(), task.fileSize(), task.sha256(), task.objectVersion(),
            task.objectMetadataDigest(), task.operationId(), task.operationType(), task.authorizationId(),
            task.authorizationItemId(), "CLAIMED", task.attempts() + 1, null, leaseUntil, claimToken, null,
            task.createdAt(), null
        ));
        return true;
    }

    @Override
    public synchronized boolean markDone(long taskId, String claimToken, Instant completedAt) {
        ExternalAttachmentDeleteTaskRecord task = records.get(taskId);
        if (task == null || !"CLAIMED".equals(task.status()) ||
            claimToken == null || !claimToken.equals(task.claimToken())) return false;
        records.put(taskId, new ExternalAttachmentDeleteTaskRecord(
            task.id(), task.taskType(), task.tenantCode(), task.tenantId(), task.fenceKey(), task.attachmentId(),
            task.sourceCode(), task.objectKey(), task.fileSize(), task.sha256(), task.objectVersion(),
            task.objectMetadataDigest(), task.operationId(), task.operationType(), task.authorizationId(),
            task.authorizationItemId(), "DONE", task.attempts(), null, null, null, null, task.createdAt(), completedAt
        ));
        return true;
    }

    @Override
    public synchronized boolean markRetry(
        long taskId, String claimToken, Instant nextAttemptAt, String safeErrorCode
    ) {
        ExternalAttachmentDeleteTaskRecord task = records.get(taskId);
        if (task == null || !"CLAIMED".equals(task.status()) ||
            claimToken == null || !claimToken.equals(task.claimToken())) return false;
        records.put(taskId, new ExternalAttachmentDeleteTaskRecord(
            task.id(), task.taskType(), task.tenantCode(), task.tenantId(), task.fenceKey(), task.attachmentId(),
            task.sourceCode(), task.objectKey(), task.fileSize(), task.sha256(), task.objectVersion(),
            task.objectMetadataDigest(), task.operationId(), task.operationType(), task.authorizationId(),
            task.authorizationItemId(), "RETRY", task.attempts(), nextAttemptAt, null, null, safeErrorCode,
            task.createdAt(), null
        ));
        return true;
    }

    @Override
    public synchronized boolean markBlocked(long taskId, String claimToken, String safeErrorCode) {
        ExternalAttachmentDeleteTaskRecord task = records.get(taskId);
        if (task == null || !"CLAIMED".equals(task.status()) ||
            claimToken == null || !claimToken.equals(task.claimToken())) return false;
        records.put(taskId, new ExternalAttachmentDeleteTaskRecord(
            task.id(), task.taskType(), task.tenantCode(), task.tenantId(), task.fenceKey(), task.attachmentId(),
            task.sourceCode(), task.objectKey(), task.fileSize(), task.sha256(), task.objectVersion(),
            task.objectMetadataDigest(), task.operationId(), task.operationType(), task.authorizationId(),
            task.authorizationItemId(), "BLOCKED", task.attempts(), null, null, null, safeErrorCode,
            task.createdAt(), null
        ));
        return true;
    }

    @Override
    public synchronized boolean markBlockedWithoutClaim(long taskId, String safeErrorCode) {
        ExternalAttachmentDeleteTaskRecord task = records.get(taskId);
        if (task == null || !isDue(task, Instant.now())) return false;
        records.put(taskId, new ExternalAttachmentDeleteTaskRecord(
            task.id(), task.taskType(), task.tenantCode(), task.tenantId(), task.fenceKey(), task.attachmentId(),
            task.sourceCode(), task.objectKey(), task.fileSize(), task.sha256(), task.objectVersion(),
            task.objectMetadataDigest(), task.operationId(), task.operationType(), task.authorizationId(),
            task.authorizationItemId(), "BLOCKED", task.attempts(), null, null, null, safeErrorCode,
            task.createdAt(), null
        ));
        return true;
    }

    @Override
    public Optional<ExternalAttachmentDeleteTaskRecord> find(long taskId) {
        return Optional.ofNullable(records.get(taskId));
    }

    private boolean isDue(ExternalAttachmentDeleteTaskRecord task, Instant now) {
        return switch (task.status()) {
            case "PENDING" -> true;
            case "RETRY" -> task.nextAttemptAt() == null || !task.nextAttemptAt().isAfter(now);
            case "CLAIMED", "PROCESSING" -> task.leaseUntil() != null && !task.leaseUntil().isAfter(now);
            default -> false;
        };
    }
}
