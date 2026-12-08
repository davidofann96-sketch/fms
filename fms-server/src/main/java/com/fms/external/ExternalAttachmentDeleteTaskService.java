package com.fms.external;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.AuditService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleFenceRepository;
import com.fms.tenant.TenantLifecycleFenceState;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 提交后异步删除企业销毁留下的附件对象；数据库任务本身参与原销毁事务。
 *
 * <p>生命周期任务必须由不可变授权信封逐字段授权。普通孤立附件清理
 * 没有信封，并且只能在企业与生命周期锚点都为 enabled 时执行。</p>
 */
@Service
class ExternalAttachmentDeleteTaskService {
    private static final Logger log = LoggerFactory.getLogger(ExternalAttachmentDeleteTaskService.class);
    private static final Duration CLAIM_LEASE = Duration.ofMinutes(5);
    private static final Duration RETRY_DELAY = Duration.ofSeconds(5);
    private static final int DEFAULT_BATCH_SIZE = 100;
    private static final String DELETE_FAILURE = "OBJECT_DELETE_FAILED";
    private static final String OUTCOME_PERSIST_FAILED = "OUTCOME_PERSIST_FAILED";
    private static final String OBJECT_SCOPE_MISMATCH = "OBJECT_SCOPE_MISMATCH";
    private static final String OBJECT_INTEGRITY_MISMATCH = "OBJECT_INTEGRITY_MISMATCH";
    private static final String AUTHORIZATION_INVALID = "AUTHORIZATION_INVALID";
    private static final String TENANT_STATE_INVALID = "TENANT_STATE_INVALID";
    private static final String ACTIVE_ATTACHMENT_REFERENCE = "ACTIVE_ATTACHMENT_REFERENCE";
    private static final String OBJECT_CONDITION_MISMATCH = "OBJECT_CONDITION_MISMATCH";
    private static final String VALIDATION_RETRYABLE_FAILURE = "VALIDATION_RETRYABLE_FAILURE";

    private final JdbcTemplate jdbcTemplate;
    private final ExternalAttachmentDeleteTaskRepository repository;
    private final AttachmentObjectStore objectStore;
    private final Clock clock;
    private final ExternalAttachmentDeleteAuthorizationRepository authorizationRepository;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final TenantLifecycleFenceRepository lifecycleFence;
    private final TransactionTemplate transactionTemplate;
    private final TransactionTemplate requiresNew;

    @Autowired
    ExternalAttachmentDeleteTaskService(
        JdbcTemplate jdbcTemplate,
        ExternalAttachmentDeleteTaskRepository repository,
        AttachmentObjectStore objectStore,
        ExternalAttachmentDeleteAuthorizationRepository authorizationRepository,
        AuditService auditService,
        ObjectMapper objectMapper,
        PlatformTransactionManager transactionManager,
        TenantLifecycleFenceRepository lifecycleFence
    ) {
        this(
            jdbcTemplate, repository, objectStore, Clock.systemUTC(), authorizationRepository,
            auditService, objectMapper, transactionManager, lifecycleFence
        );
    }

    /** Compatibility constructor for isolated tests; identity-bound work fails closed without the repository. */
    ExternalAttachmentDeleteTaskService(
        JdbcTemplate jdbcTemplate,
        ExternalAttachmentDeleteTaskRepository repository,
        AttachmentObjectStore objectStore,
        ExternalAttachmentDeleteAuthorizationRepository authorizationRepository,
        AuditService auditService,
        ObjectMapper objectMapper,
        PlatformTransactionManager transactionManager
    ) {
        this(
            jdbcTemplate, repository, objectStore, Clock.systemUTC(), authorizationRepository,
            auditService, objectMapper, transactionManager, null
        );
    }

    ExternalAttachmentDeleteTaskService(
        JdbcTemplate jdbcTemplate,
        ExternalAttachmentDeleteTaskRepository repository,
        AttachmentObjectStore objectStore,
        Clock clock,
        ExternalAttachmentDeleteAuthorizationRepository authorizationRepository,
        AuditService auditService,
        ObjectMapper objectMapper,
        PlatformTransactionManager transactionManager,
        TenantLifecycleFenceRepository lifecycleFence
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.repository = repository;
        this.objectStore = objectStore;
        this.clock = clock;
        this.authorizationRepository = authorizationRepository;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.lifecycleFence = lifecycleFence;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.requiresNew = new TransactionTemplate(transactionManager);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    ExternalAttachmentDeleteTaskService(
        JdbcTemplate jdbcTemplate,
        ExternalAttachmentDeleteTaskRepository repository,
        AttachmentObjectStore objectStore,
        Clock clock,
        ExternalAttachmentDeleteAuthorizationRepository authorizationRepository,
        AuditService auditService,
        ObjectMapper objectMapper,
        PlatformTransactionManager transactionManager
    ) {
        this(
            jdbcTemplate, repository, objectStore, clock, authorizationRepository,
            auditService, objectMapper, transactionManager, null
        );
    }

    /** 在同一数据库事务内登记孤立对象元数据；生命周期任务不得使用此入口。 */
    void enqueueForTenant(String tenantCode) {
        if (lifecycleFence == null || tenantCode == null || tenantCode.isBlank()) return;
        transactionTemplate.executeWithoutResult(status -> {
            TenantLifecycleFenceState locked;
            try {
                locked = lifecycleFence.lockForShare(tenantCode);
            } catch (RuntimeException invalidIdentity) {
                return;
            }
            if (locked == null || locked.tenantId() <= 0
                || !tenantCode.equals(locked.tenantCode())
                || !TenantLifecycleFenceRepository.keyFor(tenantCode).equals(locked.fenceKey())
                || locked.status() != com.fms.tenant.TenantStatus.enabled
                || !tenantRecordIsEnabled(tenantCode)) {
                return;
            }
            jdbcTemplate.query("""
                SELECT attachment_id, tenant_code, source_code, object_key, file_size, sha256
                FROM external_attachment
                WHERE tenant_code = ? ORDER BY attachment_id
                """, resultSet -> {
                    String rowTenant = resultSet.getString("tenant_code");
                    if (!tenantCode.equals(rowTenant)) return;
                    String objectKey = resultSet.getString("object_key");
                    AttachmentObjectMetadata metadata = objectStore.inspectIfExists(objectKey).orElse(null);
                    repository.enqueue(new ExternalAttachmentDeleteTaskRecord(
                        null, "ORPHAN_CLEANUP", locked.tenantCode(), locked.tenantId(), locked.fenceKey(),
                        resultSet.getString("attachment_id"), resultSet.getString("source_code"), objectKey,
                        resultSet.getLong("file_size"), resultSet.getString("sha256"),
                        metadata == null ? "" : metadata.version(),
                        metadata == null ? "" : metadata.metadataDigest(), null, null, null, null,
                        "PENDING", 0, null, null, null, null, Instant.now(), null
                    ));
                }, tenantCode);
        });
    }

    private boolean tenantRecordIsEnabled(String tenantCode) {
        try {
            String status = jdbcTemplate.queryForObject("""
                SELECT JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.status'))
                FROM fms_repository_state
                WHERE state_namespace = 'tenant' AND state_key = ?
                """, String.class, tenantCode);
            return "enabled".equals(status);
        } catch (RuntimeException failure) {
            return false;
        }
    }

    /** Package boundary used by the archive service after it has issued an envelope. */
    void enqueue(ExternalAttachmentDeleteTaskRecord task) {
        repository.enqueue(task);
    }

    DeleteTaskRunResult runOnce() {
        rejectOuterTransaction();
        return runOnce(null, DEFAULT_BATCH_SIZE);
    }

    DeleteTaskRunResult runOnce(String tenantCode, int limit) {
        rejectOuterTransaction();
        int safeLimit = Math.max(1, Math.min(limit, 500));
        Instant now = clock.instant();
        List<ExternalAttachmentDeleteTaskRecord> candidates;
        try {
            candidates = repository.findDue(tenantCode, now, safeLimit);
        } catch (RuntimeException failure) {
            log.warn("External attachment object deletion task scan failed, outcome=SCAN_FAILED");
            return new DeleteTaskRunResult(0, 0, 0, 0, 0, 1);
        }

        int claimed = 0;
        int done = 0;
        int retried = 0;
        int blocked = 0;
        int failed = 0;
        for (ExternalAttachmentDeleteTaskRecord candidate : candidates) {
            ClaimAttempt claimAttempt = claimInTransaction(candidate);
            if (claimAttempt.outcome() == ClaimOutcome.BLOCKED) {
                blocked++;
                continue;
            }
            if (claimAttempt.outcome() == ClaimOutcome.FAILED) {
                failed++;
                continue;
            }
            if (claimAttempt.outcome() != ClaimOutcome.CLAIMED) continue;
            String claimToken = claimAttempt.claimToken();
            claimed++;
            PostClaimResult postClaim = processClaimedTask(claimAttempt.task(), claimToken);
            if (postClaim.failed()) {
                failed++;
                if (postClaim.retryCounted()) {
                    retried++;
                }
                continue;
            }
            switch (postClaim.outcome()) {
                case DELETED -> done++;
                case RETRY -> retried++;
                case BLOCKED -> blocked++;
            }
        }
        return new DeleteTaskRunResult(candidates.size(), claimed, done, retried, blocked, failed);
    }

    /**
     * Claim 已在短事务中提交；后续所有身份锁、任务锁、对象 I/O 和终态审计
     * 必须在新的单一事务内完成。T2 回滚后才允许进入一次补偿事务 T3。
     */
    private PostClaimResult processClaimedTask(
        ExternalAttachmentDeleteTaskRecord task,
        String claimToken
    ) {
        try {
            PostClaimResult result = requiresNew.execute(status ->
                processClaimedTaskInTransaction(task, claimToken)
            );
            if (result == null || result.compensationRequired()) {
                return persistCompensationAfterFailure(task, claimToken);
            }
            return result;
        } catch (RuntimeException failure) {
            return persistCompensationAfterFailure(task, claimToken);
        }
    }

    private PostClaimResult processClaimedTaskInTransaction(
        ExternalAttachmentDeleteTaskRecord claimSnapshot,
        String claimToken
    ) {
        IdentityLock identityLock = lockIdentityBeforeTask(claimSnapshot);
        if (!identityLock.taskLockAllowed() || claimSnapshot == null || claimSnapshot.id() == null) {
            return PostClaimResult.failure();
        }
        Optional<ExternalAttachmentDeleteTaskRecord> locked = repository.findForUpdate(claimSnapshot.id());
        if (locked.isEmpty()) return PostClaimResult.failure();
        ExternalAttachmentDeleteTaskRecord current = locked.get();
        if (!immutableFieldsMatch(claimSnapshot, current)
            || !ownsActiveClaim(current, claimToken, clock.instant())) {
            return PostClaimResult.failure();
        }

        if (identityLock.identityInvalid()) {
            if (!persistOutcomeWhileLocked(
                current, claimToken, ObjectOutcome.BLOCKED, TENANT_STATE_INVALID
            )) {
                return PostClaimResult.failureRequiringCompensation();
            }
            return PostClaimResult.completed(ObjectOutcome.BLOCKED);
        }

        Validation validation = validateBeforeClaim(current);
        if (!validation.valid()) {
            ObjectOutcome outcome = validation.retryableFailure()
                ? ObjectOutcome.RETRY : ObjectOutcome.BLOCKED;
            if (!persistOutcomeWhileLocked(current, claimToken, outcome, validation.errorCode())) {
                return PostClaimResult.failureRequiringCompensation();
            }
            return PostClaimResult.completed(outcome);
        }

        ObjectOutcome outcome;
        try {
            outcome = deleteObjectConditionally(current);
        } catch (RuntimeException failure) {
            if (!persistOutcomeWhileLocked(current, claimToken, ObjectOutcome.RETRY, DELETE_FAILURE)) {
                return PostClaimResult.failureRequiringCompensation();
            }
            log.warn("External attachment object deletion failed, taskId={}, outcome={}",
                current.id(), DELETE_FAILURE);
            return PostClaimResult.failedWithRetry();
        }
        String reason = switch (outcome) {
            case DELETED -> "DONE";
            case BLOCKED -> OBJECT_INTEGRITY_MISMATCH;
            case RETRY -> OBJECT_CONDITION_MISMATCH;
        };
        if (!persistOutcomeWhileLocked(current, claimToken, outcome, reason)) {
            return PostClaimResult.failureRequiringCompensation();
        }
        return PostClaimResult.completed(outcome);
    }

    /** T2 失败后的单次补偿事务；只恢复任务状态，不重复访问对象。 */
    private PostClaimResult persistCompensationAfterFailure(
        ExternalAttachmentDeleteTaskRecord claimSnapshot,
        String claimToken
    ) {
        try {
            Boolean committed = requiresNew.execute(status -> {
                IdentityLock identityLock = lockIdentityBeforeTask(claimSnapshot);
                if (!identityLock.taskLockAllowed() || claimSnapshot == null || claimSnapshot.id() == null) {
                    return false;
                }
                Optional<ExternalAttachmentDeleteTaskRecord> locked =
                    repository.findForUpdate(claimSnapshot.id());
                if (locked.isEmpty()) return false;
                ExternalAttachmentDeleteTaskRecord current = locked.get();
                if (!immutableFieldsMatch(claimSnapshot, current)
                    || !ownsActiveClaim(current, claimToken, clock.instant())) {
                    return false;
                }
                return persistOutcomeWhileLocked(
                    current, claimToken, ObjectOutcome.RETRY, OUTCOME_PERSIST_FAILED
                );
            });
            if (Boolean.TRUE.equals(committed)) return PostClaimResult.failedWithRetry();
        } catch (RuntimeException retryFailure) {
            log.warn(
                "External attachment deletion retry state could not be saved, taskId={}, outcome=RETRY_STATE_FAILED",
                claimSnapshot == null ? null : claimSnapshot.id()
            );
        }
        return PostClaimResult.failure();
    }

    /** 任务行已由当前事务锁定；结果 CAS 与终态审计不可拆开。 */
    private boolean persistOutcomeWhileLocked(
        ExternalAttachmentDeleteTaskRecord current,
        String claimToken,
        ObjectOutcome outcome,
        String reason
    ) {
        Instant now = clock.instant();
        boolean changed = switch (outcome) {
            case DELETED -> repository.markDone(current.id(), claimToken, now);
            case RETRY -> repository.markRetry(current.id(), claimToken, now.plus(RETRY_DELAY), reason);
            case BLOCKED -> repository.markBlocked(current.id(), claimToken, reason);
        };
        if (!changed) return false;
        audit(current, actionFor(outcome), reason);
        return true;
    }

    private boolean immutableFieldsMatch(
        ExternalAttachmentDeleteTaskRecord expected,
        ExternalAttachmentDeleteTaskRecord actual
    ) {
        return expected != null && actual != null
            && Objects.equals(expected.taskType(), actual.taskType())
            && Objects.equals(expected.tenantCode(), actual.tenantCode())
            && expected.tenantId() == actual.tenantId()
            && Objects.equals(expected.fenceKey(), actual.fenceKey())
            && Objects.equals(expected.attachmentId(), actual.attachmentId())
            && Objects.equals(expected.sourceCode(), actual.sourceCode())
            && Objects.equals(expected.objectKey(), actual.objectKey())
            && expected.fileSize() == actual.fileSize()
            && Objects.equals(expected.sha256(), actual.sha256())
            && Objects.equals(expected.objectVersion(), actual.objectVersion())
            && Objects.equals(expected.objectMetadataDigest(), actual.objectMetadataDigest())
            && Objects.equals(expected.operationId(), actual.operationId())
            && Objects.equals(expected.operationType(), actual.operationType())
            && Objects.equals(expected.authorizationId(), actual.authorizationId())
            && Objects.equals(expected.authorizationItemId(), actual.authorizationItemId());
    }

    private boolean ownsActiveClaim(
        ExternalAttachmentDeleteTaskRecord task, String claimToken, Instant now
    ) {
        return task != null && claimToken != null && !claimToken.isBlank()
            && claimToken.equals(task.claimToken())
            && ("CLAIMED".equals(task.status()) || "PROCESSING".equals(task.status()))
            && task.leaseUntil() != null && task.leaseUntil().isAfter(now);
    }

    private String actionFor(ObjectOutcome outcome) {
        return switch (outcome) {
            case DELETED -> "EXTERNAL_ATTACHMENT_DELETE_DONE";
            case RETRY -> "EXTERNAL_ATTACHMENT_DELETE_RETRY";
            case BLOCKED -> "EXTERNAL_ATTACHMENT_DELETE_BLOCKED";
        };
    }

    private ClaimAttempt claimInTransaction(ExternalAttachmentDeleteTaskRecord candidate) {
        String claimToken = UUID.randomUUID().toString();
        try {
            ClaimAttempt result = requiresNew.execute(status -> {
                IdentityLock identityLock = lockIdentityBeforeTask(candidate);
                if (!identityLock.taskLockAllowed()) return ClaimAttempt.failed();
                if (identityLock.identityInvalid()) {
                    Optional<ExternalAttachmentDeleteTaskRecord> invalidTask = repository.findForUpdate(candidate.id());
                    if (invalidTask.isEmpty() || !due(invalidTask.get(), clock.instant())) {
                        return ClaimAttempt.notClaimed();
                    }
                    if (!repository.markBlockedWithoutClaim(candidate.id(), TENANT_STATE_INVALID)) {
                        return ClaimAttempt.failed();
                    }
                    audit(invalidTask.get(), "EXTERNAL_ATTACHMENT_DELETE_BLOCKED", TENANT_STATE_INVALID);
                    return ClaimAttempt.blocked();
                }
                Optional<ExternalAttachmentDeleteTaskRecord> locked = repository.findForUpdate(candidate.id());
                Instant dueNow = clock.instant();
                if (locked.isEmpty() || !due(locked.get(), dueNow)) return ClaimAttempt.notClaimed();
                ExternalAttachmentDeleteTaskRecord task = locked.get();
                Validation preflight = validateBeforeClaim(task);
                if (!preflight.valid()) {
                    if (preflight.retryableFailure()) return ClaimAttempt.failed();
                    if (!repository.markBlockedWithoutClaim(task.id(), preflight.errorCode())) {
                        return ClaimAttempt.failed();
                    }
                    audit(task, "EXTERNAL_ATTACHMENT_DELETE_BLOCKED", preflight.errorCode());
                    return ClaimAttempt.blocked();
                }
                boolean leaseExpired = ("CLAIMED".equals(task.status()) || "PROCESSING".equals(task.status()))
                    && task.leaseUntil() != null && !task.leaseUntil().isAfter(dueNow);
                Instant claimNow = clock.instant();
                if (!repository.claim(task.id(), claimToken, claimNow, claimNow.plus(CLAIM_LEASE))) {
                    return ClaimAttempt.notClaimed();
                }
                if (leaseExpired) audit(task, "EXTERNAL_ATTACHMENT_DELETE_LEASE_EXPIRED", "LEASE_EXPIRED");
                audit(task, "EXTERNAL_ATTACHMENT_DELETE_CLAIMED", "CLAIMED");
                return ClaimAttempt.claimed(task, claimToken);
            });
            return result == null ? ClaimAttempt.failed() : result;
        } catch (RuntimeException failure) {
            log.warn("External attachment object deletion task claim failed, taskId={}, outcome=CLAIM_FAILED",
                candidate.id());
            return ClaimAttempt.failed();
        }
    }

    private boolean due(ExternalAttachmentDeleteTaskRecord task, Instant now) {
        return switch (task.status()) {
            case "PENDING" -> true;
            case "RETRY" -> task.nextAttemptAt() == null || !task.nextAttemptAt().isAfter(now);
            case "CLAIMED", "PROCESSING" -> task.leaseUntil() != null && !task.leaseUntil().isAfter(now);
            default -> false;
        };
    }

    private void rejectOuterTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalTransactionStateException("附件删除 worker 不得加入外层事务");
        }
    }

    /** Acquire the lifecycle-side lock before the task row. */
    private IdentityLock lockIdentityBeforeTask(ExternalAttachmentDeleteTaskRecord task) {
        if (lifecycleFence == null || task == null || task.tenantCode() == null || task.tenantCode().isBlank()) {
            return IdentityLock.invalid();
        }
        try {
            if (task.orphanCleanupTask() || "RESET".equals(task.operationType())) {
                try {
                    return IdentityLock.acquired(lifecycleFence.lockForShare(task.tenantCode()));
                } catch (TenantLifecycleFenceException invalidIdentity) {
                    // Stable code lock is held, so it is safe to serialize the task
                    // row and block a structurally invalid identity without object I/O.
                    return invalidIdentity.getCause() == null
                        ? IdentityLock.invalidWithTaskLock() : IdentityLock.failed();
                }
            }
            if (task.lifecycleTask() && "DELETE".equals(task.operationType())) {
                try {
                    // DELETE 任务可能只剩退休 identity，没有 active fence。
                    // 在当前 T1/T2/T3 事务内先确认稳定编码行，再由
                    // lockForShare 重新取得并保持该锁，随后尝试锁 active fence；
                    // 不能退回依赖 REPEATABLE_READ 的 registry 间隙锁。
                    lifecycleFence.lockExistingCodeForShare(task.tenantCode());
                } catch (RuntimeException structuralIdentityFailure) {
                    return IdentityLock.failed();
                }
                try {
                    return IdentityLock.acquired(lifecycleFence.lockForShare(task.tenantCode()));
                } catch (TenantLifecycleFenceException structuralIdentityFailure) {
                    if (structuralIdentityFailure.getCause() != null) return IdentityLock.failed();
                    // A missing active fence is the expected retired-DELETE shape;
                    // the stable code lock acquired above is still held by this tx.
                    return IdentityLock.acquired(null);
                }
            }
            try {
                lifecycleFence.lockExistingCodeForShare(task.tenantCode());
            } catch (RuntimeException structuralIdentityFailure) {
                return IdentityLock.failed();
            }
            return IdentityLock.acquired(null);
        } catch (RuntimeException failure) {
            return IdentityLock.failed();
        }
    }

    private Validation validateBeforeClaim(ExternalAttachmentDeleteTaskRecord task) {
        if (task == null || task.id() == null || task.tenantCode() == null
            || task.attachmentId() == null || task.sourceCode() == null) {
            return Validation.invalid(AUTHORIZATION_INVALID);
        }
        if (!objectKeyBelongsToScope(task)) return Validation.invalid(OBJECT_SCOPE_MISMATCH);
        if (task.lifecycleTask()) return validateLifecycleTask(task);
        if (task.orphanCleanupTask()) return validateOrphanTask(task);
        return Validation.invalid(AUTHORIZATION_INVALID);
    }

    private Validation validateLifecycleTask(ExternalAttachmentDeleteTaskRecord task) {
        if (authorizationRepository == null || objectMapper == null
            || lifecycleFence == null
            || task.operationId() == null || task.operationType() == null
            || task.authorizationId() == null || task.authorizationItemId() == null
            || task.tenantId() <= 0 || task.fenceKey() == null || task.fenceKey().isBlank()) {
            return Validation.invalid(AUTHORIZATION_INVALID);
        }
        if (!("RESET".equals(task.operationType()) || "DELETE".equals(task.operationType()))) {
            return Validation.invalid(AUTHORIZATION_INVALID);
        }
        Optional<ExternalAttachmentDeleteAuthorizationRecord> envelope;
        try {
            envelope = authorizationRepository.findById(task.authorizationId());
        } catch (RuntimeException failure) {
            return Validation.retryable(VALIDATION_RETRYABLE_FAILURE);
        }
        if (envelope.isEmpty()) return Validation.invalid(AUTHORIZATION_INVALID);
        ExternalAttachmentDeleteAuthorizationRecord authorization = envelope.get();
        List<ExternalAttachmentDeleteAuthorizationItemRecord> items;
        try {
            items = authorizationRepository.findItems(authorization.id());
        } catch (RuntimeException failure) {
            return Validation.retryable(VALIDATION_RETRYABLE_FAILURE);
        }
        Optional<ExternalAttachmentDeleteAuthorizationItemRecord> item = items.stream()
            .filter(candidate -> Objects.equals(candidate.id(), task.authorizationItemId()))
            .findFirst();
        if (item.isEmpty() || !envelopeMatchesTask(authorization, task, item.get())
            || items.size() != authorization.attachmentCount()
            || !validDigest(authorization.envelopeSha256())
            || !validDigest(authorization.attachmentManifestSha256())
            || !sameDigest(authorization.attachmentManifestSha256(), attachmentManifestDigest(items))
            || !sameDigest(authorization.envelopeSha256(), envelopeDigest(authorization, items))) {
            return Validation.invalid(AUTHORIZATION_INVALID);
        }
        AttachmentReferenceState attachmentReference = activeAttachmentReference(task.attachmentId());
        if (attachmentReference == AttachmentReferenceState.RETRYABLE_FAILURE) {
            return Validation.retryable(VALIDATION_RETRYABLE_FAILURE);
        }
        if (attachmentReference == AttachmentReferenceState.PRESENT) {
            return Validation.invalid(ACTIVE_ATTACHMENT_REFERENCE);
        }
        return lifecycleStateAllows(task);
    }

    private Validation validateOrphanTask(ExternalAttachmentDeleteTaskRecord task) {
        if (lifecycleFence == null
            || task.operationId() != null || task.operationType() != null
            || task.authorizationId() != null || task.authorizationItemId() != null
            || task.tenantId() <= 0 || !TenantLifecycleFenceRepository.keyFor(task.tenantCode()).equals(task.fenceKey())
            || !validDigest(task.sha256()) || task.objectVersion() == null || task.objectVersion().isBlank()
            || !validDigest(task.objectMetadataDigest())) {
            return Validation.invalid(AUTHORIZATION_INVALID);
        }
        return enabledTenantState(task);
    }

    private Validation lifecycleStateAllows(ExternalAttachmentDeleteTaskRecord task) {
        StateSnapshot state = readState(task);
        if (state.retryableFailure()) return Validation.retryable(VALIDATION_RETRYABLE_FAILURE);
        if (!state.valid()) return Validation.invalid(TENANT_STATE_INVALID);
        if ("DELETE".equals(task.operationType())) {
            return state.tenantPresent() || state.fencePresent()
                || !state.retiredRegistryIdentityMatchesTask()
                ? Validation.invalid(TENANT_STATE_INVALID) : Validation.ok();
        }
        if (!state.tenantPresent() || !state.fencePresent() || !state.sameOwner()
            || !state.activeRegistryIdentityMatchesTask()
            || !state.sameStatus() || !("enabled".equals(state.tenantStatus())
                || "disabled".equals(state.tenantStatus()))) {
            return Validation.invalid(TENANT_STATE_INVALID);
        }
        return Validation.ok();
    }

    private Validation enabledTenantState(ExternalAttachmentDeleteTaskRecord task) {
        StateSnapshot state = readState(task);
        if (state.retryableFailure()) return Validation.retryable(VALIDATION_RETRYABLE_FAILURE);
        if (!state.valid() || !state.tenantPresent() || !state.fencePresent() || !state.sameOwner()
            || !state.sameStatus() || !"enabled".equals(state.tenantStatus())) {
            return Validation.invalid(TENANT_STATE_INVALID);
        }
        return Validation.ok();
    }

    private StateSnapshot readState(ExternalAttachmentDeleteTaskRecord task) {
        try {
            List<String> tenantStatuses = jdbcTemplate.query("""
                SELECT JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.status'))
                FROM fms_repository_state
                WHERE state_namespace = 'tenant' AND state_key = ?
                """, (resultSet, rowNum) -> resultSet.getString(1), task.tenantCode());
            List<FenceRow> fences = jdbcTemplate.query("""
                SELECT f.fence_key, f.tenant_id AS fence_tenant_id, f.tenant_code, f.status,
                       r.tenant_id AS registry_tenant_id, r.tenant_code AS registry_tenant_code,
                       r.retired_at
                FROM fms_tenant_lifecycle_fence f
                LEFT JOIN fms_tenant_identity_registry r
                  ON r.tenant_id = f.tenant_id AND r.tenant_code = f.tenant_code
                WHERE f.fence_key = ?
                """, (resultSet, rowNum) -> new FenceRow(
                    resultSet.getString("fence_key"), resultSet.getString("tenant_code"),
                    resultSet.getString("status"), resultSet.getLong("fence_tenant_id"),
                    nullableLong(resultSet, "registry_tenant_id"),
                    resultSet.getString("registry_tenant_code"), resultSet.getTimestamp("retired_at")
                ), task.fenceKey());
            List<RegistryRow> registries = jdbcTemplate.query("""
                SELECT tenant_id, tenant_code, retired_at
                FROM fms_tenant_identity_registry
                WHERE tenant_id = ? AND tenant_code = ?
                """, (resultSet, rowNum) -> new RegistryRow(
                    resultSet.getLong("tenant_id"), resultSet.getString("tenant_code"),
                    resultSet.getTimestamp("retired_at")
                ), task.tenantId(), task.tenantCode());
            boolean tenantPresent = tenantStatuses.size() == 1;
            boolean fencePresent = fences.size() == 1;
            String tenantStatus = tenantPresent ? tenantStatuses.getFirst() : null;
            FenceRow fence = fencePresent ? fences.getFirst() : null;
            boolean statusKnown = tenantStatus == null || "enabled".equals(tenantStatus)
                || "disabled".equals(tenantStatus);
            if (fencePresent) statusKnown &= "enabled".equals(fence.status()) || "disabled".equals(fence.status());
            RegistryRow registry = registries.size() == 1 ? registries.getFirst() : null;
            boolean registryPresent = registry != null;
            boolean registryCodeMatches = registryPresent && task.tenantCode().equals(registry.tenantCode());
            boolean registryIdMatches = registryPresent && registry.tenantId() == task.tenantId();
            boolean activeFenceRegistryMatches = fence != null
                && fence.registryTenantId() != null
                && fence.registryTenantId() == fence.fenceTenantId()
                && task.tenantCode().equals(fence.registryTenantCode())
                && fence.retiredAt() == null;
            return new StateSnapshot(
                tenantPresent, fencePresent, tenantStatus, fence == null ? null : fence.status(),
                fence != null && task.tenantCode().equals(fence.tenantCode())
                    && task.fenceKey().equals(fence.fenceKey())
                    && task.tenantId() == fence.fenceTenantId()
                    && activeFenceRegistryMatches,
                 registryPresent, registryIdMatches && registryCodeMatches,
                 registryPresent && registry.retiredAt() == null,
                 statusKnown,
                 ValidationState.VALID
             );
        } catch (RuntimeException failure) {
            return StateSnapshot.retryable();
        }
    }

    private Long nullableLong(java.sql.ResultSet resultSet, String column) throws java.sql.SQLException {
        long value = resultSet.getLong(column);
        return resultSet.wasNull() ? null : value;
    }

    private AttachmentReferenceState activeAttachmentReference(String attachmentId) {
        try {
            Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM external_attachment WHERE attachment_id = ?", Integer.class, attachmentId
            );
            return count != null && count > 0
                ? AttachmentReferenceState.PRESENT : AttachmentReferenceState.ABSENT;
        } catch (RuntimeException failure) {
            return AttachmentReferenceState.RETRYABLE_FAILURE;
        }
    }

    private ObjectOutcome deleteObjectConditionally(ExternalAttachmentDeleteTaskRecord task) {
        Optional<AttachmentObjectMetadata> actual = objectStore.inspectIfExists(task.objectKey());
        if (actual.isEmpty()) return ObjectOutcome.DELETED;
        if (!actual.get().matches(
            task.objectVersion(), task.fileSize(), task.sha256(), task.objectMetadataDigest()
        )) {
            return ObjectOutcome.BLOCKED;
        }
        boolean deleted = objectStore.deleteIfMatches(
            task.objectKey(), task.objectVersion(), task.fileSize(), task.sha256(), task.objectMetadataDigest()
        );
        if (deleted) return ObjectOutcome.DELETED;
        return objectStore.inspectIfExists(task.objectKey()).isEmpty()
            ? ObjectOutcome.DELETED : ObjectOutcome.BLOCKED;
    }

    private boolean envelopeMatchesTask(
        ExternalAttachmentDeleteAuthorizationRecord envelope,
        ExternalAttachmentDeleteTaskRecord task,
        ExternalAttachmentDeleteAuthorizationItemRecord item
    ) {
        return Objects.equals(envelope.id(), task.authorizationId())
            && envelope.operationId().equals(task.operationId())
            && envelope.operationType().equals(task.operationType())
            && envelope.tenantId() == task.tenantId()
            && envelope.tenantCode().equals(task.tenantCode())
            && envelope.fenceKey().equals(task.fenceKey())
            && item.authorizationId() == envelope.id()
            && Objects.equals(item.id(), task.authorizationItemId())
            && item.tenantId() == task.tenantId()
            && item.tenantCode().equals(task.tenantCode())
            && item.sourceCode().equals(task.sourceCode())
            && item.attachmentId().equals(task.attachmentId())
            && item.objectKey().equals(task.objectKey())
            && item.fileSize() == task.fileSize()
            && sameDigest(item.sha256(), task.sha256())
            && item.objectVersion().equals(task.objectVersion())
            && sameDigest(item.objectMetadataDigest(), task.objectMetadataDigest());
    }

    private String attachmentManifestDigest(List<ExternalAttachmentDeleteAuthorizationItemRecord> items) {
        if (objectMapper == null) return "";
        try {
            return sha256(objectMapper.writeValueAsString(items.stream()
                .map(item -> new ManifestItemDigest(
                    item.attachmentId(), item.sourceCode(), item.objectKey(), item.fileSize(), item.sha256(),
                    item.objectVersion(), item.objectMetadataDigest()
                ))
                .sorted(Comparator.comparing(ManifestItemDigest::attachmentId,
                    Comparator.nullsFirst(String::compareTo)))
                .toList()));
        } catch (JsonProcessingException exception) {
            return "";
        }
    }

    private String envelopeDigest(
        ExternalAttachmentDeleteAuthorizationRecord envelope,
        List<ExternalAttachmentDeleteAuthorizationItemRecord> items
    ) {
        if (objectMapper == null) return "";
        try {
            return sha256(objectMapper.writeValueAsString(new EnvelopeDigest(
                envelope.operationId(), envelope.operationType(), envelope.tenantId(), envelope.tenantCode(),
                envelope.fenceKey(), envelope.archiveSha256(), envelope.archiveStateDigest(),
                envelope.attachmentManifestSha256(), items.stream()
                    .map(item -> new ItemDigest(
                        item.tenantId(), item.tenantCode(), item.sourceCode(), item.attachmentId(), item.objectKey(),
                        item.fileSize(), item.sha256(), item.objectVersion(), item.objectMetadataDigest()
                    ))
                    .sorted(Comparator.comparing(ItemDigest::attachmentId, Comparator.nullsFirst(String::compareTo)))
                    .toList()
            )));
        } catch (JsonProcessingException exception) {
            return "";
        }
    }

    private boolean objectKeyBelongsToScope(ExternalAttachmentDeleteTaskRecord task) {
        if (task.tenantCode() == null || !task.tenantCode().matches("^[A-Za-z0-9_-]{1,32}$")
            || task.sourceCode() == null || !task.sourceCode().matches("^[A-Za-z0-9_-]{1,32}$")
            || task.objectKey() == null || task.objectKey().isBlank() || task.objectKey().contains("\\")
            || task.objectKey().contains(":") || task.objectKey().contains("..")) {
            return false;
        }
        try {
            String normalized = Path.of(task.objectKey()).normalize().toString()
                .replace(java.io.File.separatorChar, '/');
            String expectedPrefix = task.tenantCode() + "/" + task.sourceCode() + "/";
            return normalized.equals(task.objectKey()) && normalized.startsWith(expectedPrefix);
        } catch (InvalidPathException invalidPath) {
            return false;
        }
    }

    private void audit(ExternalAttachmentDeleteTaskRecord task, String action, String reason) {
        if (auditService == null) return;
        String fromStatus = task.status() == null ? "" : task.status();
        String toStatus = switch (action) {
            case "EXTERNAL_ATTACHMENT_DELETE_DONE" -> "DONE";
            case "EXTERNAL_ATTACHMENT_DELETE_RETRY" -> "RETRY";
            case "EXTERNAL_ATTACHMENT_DELETE_BLOCKED" -> "BLOCKED";
            case "EXTERNAL_ATTACHMENT_DELETE_CLAIMED",
                "EXTERNAL_ATTACHMENT_DELETE_LEASE_EXPIRED" -> "CLAIMED";
            default -> fromStatus;
        };
        String operationType = task.operationType() == null ? "" : task.operationType();
        String operationId = task.operationId() == null ? "" : task.operationId();
        auditService.record(
            task.tenantCode(), action, "EXTERNAL_ATTACHMENT_DELETE_TASK",
            task.operationId() == null ? String.valueOf(task.id()) : task.operationId(),
            null, "from=" + fromStatus + ";to=" + toStatus + ";operationType=" + operationType
                + ";operationId=" + operationId + ";taskId=" + task.id()
                + ";attachmentId=" + task.attachmentId() + ";reason=" + reason
        );
    }

    private boolean validDigest(String value) {
        return value != null && value.length() == 64 && value.matches("[0-9a-fA-F]{64}");
    }

    private boolean sameDigest(String first, String second) {
        if (!validDigest(first) || !validDigest(second)) return false;
        return MessageDigest.isEqual(
            first.toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII),
            second.toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII)
        );
    }

    private String sha256(String value) {
        return sha256(value.getBytes(StandardCharsets.UTF_8));
    }

    private String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }

    private record PostClaimResult(
        ObjectOutcome outcome, boolean failed, boolean retryCounted, boolean compensationRequired
    ) {
        static PostClaimResult completed(ObjectOutcome outcome) {
            return new PostClaimResult(outcome, false, false, false);
        }

        static PostClaimResult failure() {
            return new PostClaimResult(null, true, false, false);
        }

        static PostClaimResult failureRequiringCompensation() {
            return new PostClaimResult(null, true, false, true);
        }

        static PostClaimResult failedWithRetry() {
            return new PostClaimResult(null, true, true, false);
        }
    }

    private enum ObjectOutcome { DELETED, BLOCKED, RETRY }

    private enum ClaimOutcome { CLAIMED, NOT_DUE, BLOCKED, FAILED }

    private record ClaimAttempt(
        ClaimOutcome outcome, ExternalAttachmentDeleteTaskRecord task, String claimToken
    ) {
        static ClaimAttempt claimed(ExternalAttachmentDeleteTaskRecord task, String claimToken) {
            return new ClaimAttempt(ClaimOutcome.CLAIMED, task, claimToken);
        }

        static ClaimAttempt notClaimed() { return new ClaimAttempt(ClaimOutcome.NOT_DUE, null, null); }
        static ClaimAttempt blocked() { return new ClaimAttempt(ClaimOutcome.BLOCKED, null, null); }
        static ClaimAttempt failed() { return new ClaimAttempt(ClaimOutcome.FAILED, null, null); }
    }

    private enum ValidationState { VALID, TERMINAL_INVALID, RETRYABLE_FAILURE }

    private record Validation(ValidationState state, String errorCode) {
        static Validation ok() { return new Validation(ValidationState.VALID, null); }
        static Validation invalid(String errorCode) {
            return new Validation(ValidationState.TERMINAL_INVALID, errorCode);
        }
        static Validation retryable(String errorCode) {
            return new Validation(ValidationState.RETRYABLE_FAILURE, errorCode);
        }
        boolean valid() { return state == ValidationState.VALID; }
        boolean retryableFailure() { return state == ValidationState.RETRYABLE_FAILURE; }
    }

    private record StateSnapshot(
        boolean tenantPresent,
        boolean fencePresent,
        String tenantStatus,
        String fenceStatus,
        boolean sameOwner,
        boolean registryPresent,
        boolean registryIdentityMatchesTask,
        boolean registryActive,
        boolean statusKnown,
        ValidationState state
    ) {
        static StateSnapshot invalid() {
            return new StateSnapshot(false, false, null, null, false, false, false, false, false,
                ValidationState.TERMINAL_INVALID);
        }
        static StateSnapshot retryable() {
            return new StateSnapshot(false, false, null, null, false, false, false, false, false,
                ValidationState.RETRYABLE_FAILURE);
        }
        boolean valid() { return state == ValidationState.VALID && statusKnown; }
        boolean retryableFailure() { return state == ValidationState.RETRYABLE_FAILURE; }
        boolean sameStatus() { return tenantStatus != null && tenantStatus.equals(fenceStatus); }
        boolean activeRegistryIdentityMatchesTask() {
            return registryPresent && registryIdentityMatchesTask && registryActive;
        }
        boolean retiredRegistryIdentityMatchesTask() {
            return registryPresent && registryIdentityMatchesTask && !registryActive;
        }
    }

    private record FenceRow(
        String fenceKey,
        String tenantCode,
        String status,
        long fenceTenantId,
        Long registryTenantId,
        String registryTenantCode,
        java.sql.Timestamp retiredAt
    ) {}

    private record RegistryRow(long tenantId, String tenantCode, java.sql.Timestamp retiredAt) {}

    private record IdentityLock(
        boolean acquired,
        boolean identityInvalid,
        boolean taskLockAllowed,
        boolean codeLockAcquired,
        TenantLifecycleFenceState state
    ) {
        static IdentityLock acquired(TenantLifecycleFenceState state) {
            return new IdentityLock(true, false, true, true, state);
        }
        static IdentityLock invalid() { return new IdentityLock(false, true, false, false, null); }
        static IdentityLock invalidWithTaskLock() {
            return new IdentityLock(false, true, true, true, null);
        }
        static IdentityLock failed() { return new IdentityLock(false, false, false, false, null); }
    }

    private enum AttachmentReferenceState { PRESENT, ABSENT, RETRYABLE_FAILURE }

    private record ItemDigest(
        long tenantId,
        String tenantCode,
        String sourceCode,
        String attachmentId,
        String objectKey,
        long fileSize,
        String sha256,
        String objectVersion,
        String objectMetadataDigest
    ) {}

    private record ManifestItemDigest(
        String attachmentId,
        String sourceCode,
        String objectKey,
        long size,
        String sha256,
        String objectVersion,
        String objectMetadataDigest
    ) {}

    private record EnvelopeDigest(
        String operationId,
        String operationType,
        long tenantId,
        String tenantCode,
        String fenceKey,
        String archiveSha256,
        String archiveStateDigest,
        String attachmentManifestSha256,
        List<ItemDigest> items
    ) {}

    record DeleteTaskRunResult(int scanned, int claimed, int done, int retried, int blocked, int failed) {}
}

final class ExternalTenantIdentity {
    private ExternalTenantIdentity() {}

    static long idForCode(String tenantCode) {
        if (tenantCode == null || tenantCode.isBlank()) return 0L;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(tenantCode.getBytes(StandardCharsets.UTF_8));
            long value = 0L;
            for (int index = 0; index < Long.BYTES; index++) {
                value = (value << 8) | (digest[index] & 0xffL);
            }
            value &= Long.MAX_VALUE;
            return value == 0L ? 1L : value;
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }
}
