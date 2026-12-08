package com.fms.external;

import com.fms.tenant.TenantLifecycleWriteGuard;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 受管附件孤立对象的幂等清理；认领互斥由附件仓储的持久化 CAS 保证。 */
@Service
class AttachmentCleanupService {
    private static final Logger log = LoggerFactory.getLogger(AttachmentCleanupService.class);
    private static final Duration UNLINKED_RETENTION = Duration.ofHours(24);
    private static final Duration CLAIM_LEASE = Duration.ofMinutes(5);
    private static final Duration RETRY_DELAY = Duration.ofSeconds(5);
    private static final int DEFAULT_BATCH_SIZE = 100;
    private static final String CLEANUP_FAILURE = "OBJECT_OR_METADATA_DELETE_FAILED";

    private final ExternalAttachmentRepository repository;
    private final AttachmentObjectStore objectStore;
    private final Clock clock;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;

    AttachmentCleanupService(
        ExternalAttachmentRepository repository,
        AttachmentObjectStore objectStore,
        Clock clock
    ) {
        this(repository, objectStore, clock, null);
    }

    AttachmentCleanupService(
        ExternalAttachmentRepository repository,
        AttachmentObjectStore objectStore,
        Clock clock,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this.repository = repository;
        this.objectStore = objectStore;
        this.clock = clock;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
    }

    @Autowired
    AttachmentCleanupService(
        ExternalAttachmentRepository repository,
        AttachmentObjectStore objectStore,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this(repository, objectStore, Clock.systemUTC(), lifecycleWriteGuard);
    }

    @Transactional
    CleanupResult runOnce(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        Instant now = clock.instant();
        Instant cutoff = now.minus(UNLINKED_RETENTION);
        List<ExternalAttachmentRecord> candidates;
        try {
            candidates = repository.findUnlinkedBefore(cutoff).stream().limit(safeLimit).toList();
        } catch (RuntimeException failure) {
            log.warn("External attachment cleanup scan failed, outcome=SCAN_FAILED");
            return new CleanupResult(0, 0, 0, 1);
        }

        int claimed = 0;
        int deleted = 0;
        int failed = 0;
        for (ExternalAttachmentRecord candidate : candidates) {
            if (!isEnabledTenant(candidate.tenantCode())) continue;
            boolean claim;
            try {
                claim = repository.claimForCleanup(
                    candidate.attachmentId(), cutoff, now, now.plus(CLAIM_LEASE)
                );
            } catch (RuntimeException failure) {
                failed++;
                log.warn("External attachment cleanup claim failed, attachmentId={}, outcome=CLAIM_FAILED",
                    candidate.attachmentId());
                continue;
            }
            if (!claim) continue;
            claimed++;
            try {
                objectStore.delete(candidate.objectKey());
                if (!repository.deleteIfUnlinked(candidate.attachmentId())) {
                    throw new IllegalStateException("attachment metadata delete was not claimed");
                }
                deleted++;
            } catch (RuntimeException failure) {
                failed++;
                try {
                    repository.markCleanupFailure(
                        candidate.attachmentId(), now.plus(RETRY_DELAY), CLEANUP_FAILURE
                    );
                } catch (RuntimeException ignored) {
                    log.warn("External attachment cleanup failure state could not be saved, attachmentId={}, outcome=RETRY_STATE_FAILED",
                        candidate.attachmentId());
                }
                log.warn("External attachment cleanup failed, attachmentId={}, outcome={}",
                    candidate.attachmentId(), CLEANUP_FAILURE);
            }
        }
        return new CleanupResult(candidates.size(), claimed, deleted, failed);
    }

    @Transactional
    CleanupResult runOnce() {
        return runOnce(DEFAULT_BATCH_SIZE);
    }

    private boolean isEnabledTenant(String tenantCode) {
        if (lifecycleWriteGuard == null) return true;
        try {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
            return true;
        } catch (RuntimeException blocked) {
            log.warn(
                "External attachment cleanup skipped tenant, tenantCode={}, outcome=LIFECYCLE_BLOCKED",
                tenantCode
            );
            return false;
        }
    }

    record CleanupResult(int scanned, int claimed, int deleted, int failed) {}
}
