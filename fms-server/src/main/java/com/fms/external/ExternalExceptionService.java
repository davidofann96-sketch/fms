package com.fms.external;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.AuditService;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.TenantExternalExceptionAuditWriter;
import com.fms.common.exception.BusinessException;
import com.fms.crossauth.CrossTenantLifecycleLockCoordinator;
import com.fms.external.ExternalDocumentAggregateRepository.ExternalDocumentAggregate;
import com.fms.external.ExternalRequestEventRepository.ExternalRequestEvent;
import com.fms.security.JwtUserPrincipal;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleFenceState;
import com.fms.tenant.TenantLifecycleWriteGuard;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 内部异常中心动作；原始请求事件只读，任何重处理都会生成新的请求事件。 */
@Service
public class ExternalExceptionService {
    private static final Set<String> REPROCESSABLE_CODES = Set.of(
        "4822", "4844", "4845", "4846"
    );
    private final ExternalRequestEventRepository events;
    private final ExternalDocumentAggregateRepository documents;
    private final ExternalSecretProtector protector;
    private final ExternalDocumentService documentService;
    private final ExternalDocumentCommandService commandService;
    private final PermissionService permissions;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final CrossTenantLifecycleLockCoordinator crossTenantLifecycleLocks;
    private final TransactionTemplate reprocessTransaction;
    private com.fms.auth.PrimaryTransactionContexts reprocessTransactions;
    private final TenantExternalExceptionAuditWriter exceptionAuditWriter;

    ExternalExceptionService(
        ExternalRequestEventRepository events,
        ExternalDocumentAggregateRepository documents,
        ExternalSecretProtector protector,
        ExternalDocumentService documentService,
        ExternalDocumentCommandService commandService,
        PermissionService permissions,
        AuditService auditService,
        ObjectMapper objectMapper
    ) {
        this(events, documents, protector, documentService, commandService, permissions, auditService, objectMapper, null);
    }

    ExternalExceptionService(
        ExternalRequestEventRepository events,
        ExternalDocumentAggregateRepository documents,
        ExternalSecretProtector protector,
        ExternalDocumentService documentService,
        ExternalDocumentCommandService commandService,
        PermissionService permissions,
        AuditService auditService,
        ObjectMapper objectMapper,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this(events, documents, protector, documentService, commandService, permissions, auditService,
            objectMapper, lifecycleWriteGuard, null);
    }

    ExternalExceptionService(
        ExternalRequestEventRepository events,
        ExternalDocumentAggregateRepository documents,
        ExternalSecretProtector protector,
        ExternalDocumentService documentService,
        ExternalDocumentCommandService commandService,
        PermissionService permissions,
        AuditService auditService,
        ObjectMapper objectMapper,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        PlatformTransactionManager transactionManager
    ) {
        this(events, documents, protector, documentService, commandService, permissions, auditService,
            objectMapper, lifecycleWriteGuard, null, transactionManager);
    }

    ExternalExceptionService(
        ExternalRequestEventRepository events,
        ExternalDocumentAggregateRepository documents,
        ExternalSecretProtector protector,
        ExternalDocumentService documentService,
        ExternalDocumentCommandService commandService,
        PermissionService permissions,
        AuditService auditService,
        ObjectMapper objectMapper,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        CrossTenantLifecycleLockCoordinator crossTenantLifecycleLocks,
        PlatformTransactionManager transactionManager
    ) {
        this(events, documents, protector, documentService, commandService, permissions, auditService,
            objectMapper, lifecycleWriteGuard, crossTenantLifecycleLocks, transactionManager, null);
    }

    @Autowired
    ExternalExceptionService(
        ExternalRequestEventRepository events,
        ExternalDocumentAggregateRepository documents,
        ExternalSecretProtector protector,
        ExternalDocumentService documentService,
        ExternalDocumentCommandService commandService,
        PermissionService permissions,
        AuditService auditService,
        ObjectMapper objectMapper,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        CrossTenantLifecycleLockCoordinator crossTenantLifecycleLocks,
        PlatformTransactionManager transactionManager,
        TenantExternalExceptionAuditWriter exceptionAuditWriter
    ) {
        this.events = events;
        this.documents = documents;
        this.protector = protector;
        this.documentService = documentService;
        this.commandService = commandService;
        this.permissions = permissions;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.crossTenantLifecycleLocks = crossTenantLifecycleLocks;
        this.exceptionAuditWriter = exceptionAuditWriter;
        this.reprocessTransaction = transactionManager == null ? null : new TransactionTemplate(transactionManager);
        if (reprocessTransaction != null) {
            reprocessTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        }
    }

    @Autowired
    void setReprocessTransactions(com.fms.auth.PrimaryTransactionContexts reprocessTransactions) {
        this.reprocessTransactions = reprocessTransactions;
    }

    ExternalDocumentResponse reprocess(long eventId) {
        // 生产入口拥有完整事务边界，禁止挂起仍持企业锁的外层事务。
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("外部异常重处理不能加入已有事务");
        }
        permissions.require("external:exception:handle");
        JwtUserPrincipal operator = permissions.currentPrincipal();
        ReprocessAttempt attempt = new ReprocessAttempt();
        try {
            if (reprocessTransaction == null) return executeReprocess(eventId, operator, attempt);
            org.springframework.transaction.support.TransactionCallback<ExternalDocumentResponse> reprocess = status -> {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCompletion(int completionStatus) {
                        attempt.rolledBack = completionStatus == STATUS_ROLLED_BACK;
                    }
                });
                return executeReprocess(eventId, operator, attempt);
            };
            return reprocessTransactions == null ? reprocessTransaction.execute(reprocess)
                : reprocessTransactions.execute(reprocessTransaction, reprocess);
        } catch (RuntimeException exception) {
            // 审计失败、提交失败和未知完成状态均不能冒充单据业务拒绝。
            if (attempt.documentFailure == exception && attempt.rolledBack) {
                permissions.require("external:exception:handle");
                throw documentService.recordInternalFailureAndTranslate(
                    attempt.request, attempt.body, attempt.sourceEvent, attempt.operator, exception
                );
            }
            throw exception;
        } finally {
            if (attempt.original != null) Arrays.fill(attempt.original, (byte) 0);
            if (attempt.body != null) Arrays.fill(attempt.body, (byte) 0);
        }
    }

    private ExternalDocumentResponse executeReprocess(long eventId, JwtUserPrincipal operator, ReprocessAttempt attempt) {
        TenantLifecycleFenceState lifecycle = lockForDocumentWrite(operator);
        ExternalRequestEvent event = requireEvent(eventId, operator.tenantCode());
        attempt.sourceEvent = event;
        attempt.operator = operator;
        if (!ExternalRequestOutcome.BUSINESS_REJECTED.name().equals(event.outcome())
            || !REPROCESSABLE_CODES.contains(event.errorCode())) {
            throw new BusinessException(4890, "仅配置型失败允许重处理", HttpStatus.CONFLICT);
        }

        attempt.original = protector.unprotect(event.encryptedBody());
        try {
            ExternalDocumentRequest request = objectMapper.readValue(attempt.original, ExternalDocumentRequest.class);
            ExternalDocumentRequest reprocessRequest = withRequestId(
                request,
                "RP-" + event.id() + "-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16)
            );
            attempt.request = reprocessRequest;
            attempt.body = objectMapper.writeValueAsBytes(reprocessRequest);
            var pending = exceptionAuditWriter == null ? null : exceptionAuditWriter.begin(AuditAction.REPROCESS);
            ExternalDocumentResponse response;
            Long newlyClaimedEventId = null;
            try {
                if (reprocessTransaction == null) {
                    response = documentService.reprocessInternal(reprocessRequest, attempt.body, event, operator);
                } else {
                    var result = documentService.reprocessInternalInMainTransaction(reprocessRequest, attempt.body, event, operator);
                    response = result.response();
                    newlyClaimedEventId = result.newlyClaimedEventId();
                }
            } catch (RuntimeException exception) {
                attempt.documentFailure = exception;
                throw exception;
            }
            if (pending == null) {
                auditService.record(event.tenantCode(), "外部单据异常重处理", "外部请求事件", Long.toString(event.id()),
                    "原请求标识=" + event.requestId() + ";错误码=" + event.errorCode(),
                    "新请求标识=" + reprocessRequest.requestId() + ";结果=" + response.requestOutcome());
            } else {
                ExternalRequestEvent written = requireAcceptedReprocess(event, reprocessRequest, response, newlyClaimedEventId);
                pending.appendSuccess(new AuditIntent(AuditAction.REPROCESS, operator, lifecycle, event.tenantCode(),
                    event.id(), auditJson(Map.of("requestId", event.requestId(), "errorCode", event.errorCode())),
                    auditJson(Map.of("requestId", written.requestId(), "result", written.outcome())), written.id()));
            }
            return response;
        } catch (java.io.IOException exception) {
            throw new BusinessException(4891, "原始请求无法安全解析，禁止重处理", HttpStatus.CONFLICT);
        }
    }

    private ExternalRequestEvent requireAcceptedReprocess(ExternalRequestEvent original, ExternalDocumentRequest request,
        ExternalDocumentResponse response, Long newlyClaimedEventId) {
        // 幂等业务响应可以复用原凭证，本次请求结果仍由自己的请求事件确认。
        ExternalRequestEvent written = events.findByRequestId(request.requestId()).orElse(null);
        if (response == null || response.requestOutcome() != ExternalRequestOutcome.ACCEPTED
            || written == null || written.id() <= 0 || written.id() == original.id()
            || newlyClaimedEventId == null || written.id() != newlyClaimedEventId
            || !request.requestId().equals(written.requestId()) || !original.tenantCode().equals(written.tenantCode())
            || !original.sourceCode().equals(written.sourceCode()) || !original.sourceNo().equals(written.sourceNo())
            || original.sourceVersion() != written.sourceVersion() || !original.action().equalsIgnoreCase(written.action())
            || !ExternalRequestOutcome.ACCEPTED.name().equals(written.outcome())
            || written.errorCode() != null || written.responseJson() == null || written.responseJson().isBlank()) {
            throw new TenantLifecycleFenceException("外部异常重处理结果与实际请求事件不一致");
        }
        return written;
    }

    /** 仅存活于一次调用；保留精确报文直到回滚后的独立记录结束。 */
    private static final class ReprocessAttempt {
        private byte[] original;
        private byte[] body;
        private ExternalDocumentRequest request;
        private ExternalRequestEvent sourceEvent;
        private JwtUserPrincipal operator;
        private RuntimeException documentFailure;
        private boolean rolledBack;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    void takeOver(long documentId) {
        permissions.require("external:exception:handle");
        JwtUserPrincipal operator = permissions.currentPrincipal();
        String tenantCode = operator.tenantCode();
        if (exceptionAuditWriter == null) {
            if (lifecycleWriteGuard != null) lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
            ExternalDocumentAggregate document = requireDocument(documentId, tenantCode);
            commandService.takeOver(documentId, tenantCode);
            auditService.record(tenantCode, "人工接管外部单据", "外部单据", Long.toString(documentId),
                document.managementMode(), "MANUAL_TAKEOVER");
            return;
        }

        TenantLifecycleFenceState lifecycle = lockForDocumentWrite(operator);
        ExternalDocumentAggregate before = requireDocument(documentId, tenantCode);
        if (isManuallyManaged(before)) return;
        var pending = exceptionAuditWriter.begin(AuditAction.TAKEOVER);
        commandService.takeOver(documentId, tenantCode);
        ExternalDocumentAggregate written = requireDocument(documentId, tenantCode);
        if (written.id() != before.id() || !before.sourceCode().equals(written.sourceCode())
            || !before.sourceNo().equals(written.sourceNo()) || before.currentVersion() != written.currentVersion()
            || !java.util.Objects.equals(before.currentVoucherId(), written.currentVoucherId())
            || !isManuallyManaged(written)) {
            throw new TenantLifecycleFenceException("人工接管结果与实际单据不一致");
        }
        pending.appendSuccess(new AuditIntent(AuditAction.TAKEOVER, operator, lifecycle, tenantCode, written.id(),
            auditJson(Map.of("managementMode", before.managementMode(), "documentStatus", before.documentStatus())),
            auditJson(Map.of("managementMode", written.managementMode(), "documentStatus", written.documentStatus()))));
    }

    private static boolean isManuallyManaged(ExternalDocumentAggregate document) {
        return "MANUAL_TAKEOVER".equals(document.managementMode())
            && ExternalDocumentState.MANUAL_TAKEOVER.name().equals(document.documentStatus());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    void restoreExternalManagement(long documentId, long eventId) {
        permissions.require("external:exception:handle");
        if (exceptionAuditWriter != null) permissions.require("external_document:restore_external_management");
        JwtUserPrincipal operator = permissions.currentPrincipal();
        TenantLifecycleFenceState lifecycle = lockForDocumentWrite(operator);
        ExternalDocumentAggregate document = requireDocument(documentId, operator.tenantCode());
        ExternalRequestEvent event = requireEvent(eventId, operator.tenantCode());
        if (!document.sourceCode().equals(event.sourceCode()) || !document.sourceNo().equals(event.sourceNo())) {
            throw new BusinessException(4892, "确认事件不属于当前外部单据", HttpStatus.CONFLICT);
        }
        var pending = exceptionAuditWriter == null ? null : exceptionAuditWriter.begin(AuditAction.RESTORE);
        documentService.restoreExternalManagementFromSnapshot(
            documentId, operator.tenantCode(), operator.username()
        );
        if (pending == null) {
            auditService.record(operator.tenantCode(), "恢复外部管理", "外部单据", Long.toString(documentId),
                "人工管理;确认事件=" + eventId, "EXTERNAL_MANAGED");
        } else {
            ExternalDocumentAggregate written = requireDocument(documentId, operator.tenantCode());
            if (written.id() != document.id() || !document.sourceCode().equals(written.sourceCode())
                || !document.sourceNo().equals(written.sourceNo()) || !"EXTERNAL_MANAGED".equals(written.managementMode())
                || !ExternalDocumentState.ACTIVE.name().equals(written.documentStatus())) {
                throw new TenantLifecycleFenceException("恢复外部管理结果与实际单据不一致");
            }
            pending.appendSuccess(new AuditIntent(AuditAction.RESTORE, operator, lifecycle, operator.tenantCode(),
                documentId, auditJson(Map.of("managementMode", document.managementMode(), "confirmationEventId", eventId)),
                auditJson(Map.of("managementMode", written.managementMode()))));
        }
    }

    private String auditJson(Object value) {
        try { return objectMapper.writeValueAsString(value); }
        catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalStateException("外部异常审计事实不可用");
        }
    }

    public enum AuditAction {
        REPROCESS("外部单据异常重处理", "外部请求事件"),
        TAKEOVER("人工接管外部单据", "外部单据"),
        RESTORE("恢复外部管理", "外部单据");

        private final String actionType, targetType;
        AuditAction(String actionType, String targetType) { this.actionType = actionType; this.targetType = targetType; }
        public String actionType() { return actionType; }
        public String targetType() { return targetType; }
    }

    /** 仅本服务在实际动作成功后签发，不能用请求参数构造。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class AuditIntent {
        private final AuditAction action;
        private final JwtUserPrincipal operator;
        private final TenantLifecycleFenceState lifecycle;
        private final String tenantCode, before, after;
        private final long targetId;
        private final AuditEventIdentity sourceIdentity;
        private final Thread thread = Thread.currentThread();
        private final org.springframework.security.core.context.SecurityContext security =
            org.springframework.security.core.context.SecurityContextHolder.getContext();
        private final org.springframework.security.core.Authentication authentication = security.getAuthentication();
        private final TransactionSynchronization marker;
        private boolean active = true, claimed;

        private AuditIntent(AuditAction action, JwtUserPrincipal operator, TenantLifecycleFenceState lifecycle, String tenantCode,
            long targetId, String before, String after) {
            this(action, operator, lifecycle, tenantCode, targetId, before, after, null);
        }

        private AuditIntent(AuditAction action, JwtUserPrincipal operator, TenantLifecycleFenceState lifecycle, String tenantCode,
            long targetId, String before, String after, Long reprocessEventId) {
            this.action = java.util.Objects.requireNonNull(action);
            this.operator = java.util.Objects.requireNonNull(operator);
            this.lifecycle = java.util.Objects.requireNonNull(lifecycle);
            this.tenantCode = java.util.Objects.requireNonNull(tenantCode);
            this.targetId = targetId;
            this.before = java.util.Objects.requireNonNull(before);
            this.after = java.util.Objects.requireNonNull(after);
            if ((action == AuditAction.REPROCESS) != (reprocessEventId != null)
                || reprocessEventId != null && (reprocessEventId <= 0 || reprocessEventId == targetId)
                || targetId <= 0 || lifecycle.tenantId() <= 0 || !tenantCode.equals(lifecycle.tenantCode())
                || lifecycle.status() != com.fms.tenant.TenantStatus.enabled || !operator.tenantCode().equals(tenantCode)
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
                throw new TenantLifecycleFenceException("外部异常成功审计证明无效");
            }
            this.sourceIdentity = reprocessEventId == null ? null : new AuditEventIdentity(
                "external.reprocess-request-accepted.v1", Long.toString(reprocessEventId), null);
            marker = new TransactionSynchronization() {
                @Override public void suspend() { active = false; }
                @Override public void afterCompletion(int status) { active = false; }
            };
            TransactionSynchronizationManager.registerSynchronization(marker);
            requireCurrent();
        }

        public void requireCurrent() {
            if (!active || thread != Thread.currentThread()
                || org.springframework.security.core.context.SecurityContextHolder.getContext() != security
                || security.getAuthentication() != authentication || authentication == null
                || !authentication.isAuthenticated() || authentication.getPrincipal() != operator
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(value -> value == marker)) {
                throw new TenantLifecycleFenceException("外部异常成功审计证明已失效");
            }
        }

        public void claim() { requireCurrent(); if (claimed) throw new TenantLifecycleFenceException("外部异常审计证明已领取"); claimed = true; }
        public AuditAction action() { requireCurrent(); return action; }
        public JwtUserPrincipal operator() { requireCurrent(); return operator; }
        public String tenantCode() { requireCurrent(); return tenantCode; }
        public long tenantId() { requireCurrent(); return lifecycle.tenantId(); }
        public long targetId() { requireCurrent(); return targetId; }
        public AuditEventIdentity sourceIdentity() { requireCurrent(); return sourceIdentity; }
        public String before() { requireCurrent(); return before; }
        public String after() { requireCurrent(); return after; }
        @Override public String toString() { return "AuditIntent[外部异常动作事实不回显]"; }
    }

    private TenantLifecycleFenceState lockForDocumentWrite(JwtUserPrincipal operator) {
        if (operator.isCrossTenant()) {
            if (crossTenantLifecycleLocks == null) {
                throw new TenantLifecycleFenceException("跨企业外部单据写入缺少有序生命周期锁");
            }
            crossTenantLifecycleLocks.lockPairForWrite(operator.homeTenantCode(), operator.tenantCode());
        }
        if (lifecycleWriteGuard != null) {
            return lifecycleWriteGuard.lockForExclusiveEnabledTenant(operator.tenantCode());
        }
        return null;
    }

    List<ExternalExceptionView> list(int limit) {
        permissions.require("external:exception:handle");
        String tenantCode = permissions.currentPrincipal().tenantCode();
        int safeLimit = Math.max(1, Math.min(limit, 200));
        return events.findRejected(tenantCode, safeLimit).stream()
            .map(event -> toView(event, tenantCode))
            .toList();
    }

    private ExternalExceptionView toView(ExternalRequestEvent event, String tenantCode) {
        ExternalDocumentAggregate document = documents.findAggregate(
            tenantCode, event.sourceCode(), event.sourceNo()
        ).orElse(null);
        return new ExternalExceptionView(
            event.id(), event.requestId(), event.sourceCode(), event.sourceNo(), event.sourceVersion(),
            event.action(), event.errorCode(),
            ExternalRequestOutcome.BUSINESS_REJECTED.name().equals(event.outcome())
                && REPROCESSABLE_CODES.contains(event.errorCode()),
            event.createTime(),
            document == null ? null : document.id(),
            document == null ? null : managementMode(document.managementMode())
        );
    }

    private String managementMode(String value) {
        return "MANUAL_TAKEOVER".equals(value) ? "MANUAL_TAKEOVER" : "EXTERNAL_MANAGED";
    }

    private ExternalRequestEvent requireEvent(long eventId, String tenantCode) {
        ExternalRequestEvent event = events.findById(eventId)
            .orElseThrow(() -> new BusinessException(4893, "外部异常事件不存在", HttpStatus.NOT_FOUND));
        if (!tenantCode.equals(event.tenantCode())) {
            throw new BusinessException(4894, "无权操作其他企业外部异常", HttpStatus.FORBIDDEN);
        }
        return event;
    }

    private ExternalDocumentAggregate requireDocument(long documentId, String tenantCode) {
        ExternalDocumentAggregate document = documents.findById(documentId)
            .orElseThrow(() -> new BusinessException(4875, "外部单据不存在", HttpStatus.NOT_FOUND));
        if (!tenantCode.equals(document.tenantCode())) {
            throw new BusinessException(4877, "无权操作其他企业外部单据", HttpStatus.FORBIDDEN);
        }
        return document;
    }

    private ExternalDocumentRequest withRequestId(ExternalDocumentRequest source, String requestId) {
        return new ExternalDocumentRequest(
            source.source(), source.sourceNo(), source.action(), source.documentType(), source.bizDate(),
            source.amount(), source.taxAmount(), source.summary(), source.sourceVersion(), source.details(),
            source.dimensions(), source.attachments(), requestId, source.schemaVersion(), source.currency(),
            source.attachmentIds(), source.cancelReason(), source.customFields()
        );
    }

    record ExternalExceptionView(
        long eventId,
        String requestId,
        String source,
        String sourceNo,
        int sourceVersion,
        String action,
        String errorCode,
        boolean reprocessable,
        java.time.LocalDateTime occurredAt,
        Long documentId,
        String managementMode
    ) {
        ExternalExceptionView(
            long eventId,
            String requestId,
            String source,
            String sourceNo,
            int sourceVersion,
            String action,
            String errorCode,
            boolean reprocessable,
            java.time.LocalDateTime occurredAt
        ) {
            this(eventId, requestId, source, sourceNo, sourceVersion, action, errorCode, reprocessable, occurredAt, null, null);
        }
    }
}
