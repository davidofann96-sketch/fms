package com.fms.external;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.common.exception.BusinessException;
import com.fms.external.ExternalDocumentAccountingActions.VoucherSnapshot;
import com.fms.external.ExternalDocumentAggregateRepository.ExternalDocumentAggregate;
import com.fms.external.ExternalDocumentVersionRepository.ExternalDocumentVersion;
import com.fms.external.ExternalDocumentVersionRepository.ExternalDocumentVersionDraft;
import com.fms.external.ExternalRequestEventRepository.ExternalRequestAttempt;
import com.fms.external.ExternalRequestEventRepository.AttemptClaim;
import com.fms.external.ExternalRequestEventRepository.ExternalRequestEvent;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.security.JwtUserPrincipal;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class ExternalDocumentCommandService {
    public enum VoucherReadPurpose { EXTERNAL_WRITE, EXTERNAL_STATUS, INTERNAL_VIEW, INTERNAL_RESTORE }

    public enum VoucherWritePurpose { EXTERNAL_WRITE, INTERNAL_RESTORE }

    public static final class VoucherReadTargetMissingException extends BusinessException {
        public VoucherReadTargetMissingException() {
            super(2401, "凭证不存在", HttpStatus.NOT_FOUND);
        }
    }

    /** 由命令服务从已核实的服务端关系签发；调用方不能用租户和任意凭证ID构造。 */
    public static final class VoucherReadTarget {
        private final String tenantCode;
        private final long voucherId;
        private final VoucherReadPurpose purpose;
        private final Runnable currentValidator;
        private final Thread owner;

        private VoucherReadTarget(String tenantCode, long voucherId, VoucherReadPurpose purpose,
            Runnable currentValidator, Thread owner) {
            this.tenantCode = tenantCode;
            this.voucherId = voucherId;
            this.purpose = purpose;
            this.currentValidator = currentValidator;
            this.owner = owner;
        }

        public String tenantCode() { return tenantCode; }
        public long voucherId() { return voucherId; }
        public VoucherReadPurpose purpose() { return purpose; }
        public void requireCurrent() {
            if (currentValidator == null || owner == null || Thread.currentThread() != owner) {
                throw new TenantLifecycleFenceException("凭证读取目标未绑定当前线程或服务端关系");
            }
            currentValidator.run();
        }
    }

    /** 由命令服务从已核实的外部单据关系签发；凭证读目标仍保持只读。 */
    public static final class VoucherWriteTarget {
        private final String tenantCode;
        private final long documentId;
        private final Long expectedVoucherId;
        private final VoucherWritePurpose purpose;
        private final String sourceCode;
        private final Long sourceEventId;
        private final Long commandEventId;
        private final String sourceNo;
        private final String requestId;
        private final String documentType;
        private final Runnable currentValidator;
        private final Runnable bindingValidator;
        private final Thread owner;
        private final List<com.fms.audit.TenantExternalVoucherAuditWriter.PreparedAudit> pendingAudits = new ArrayList<>();
        private boolean auditSynchronizationRegistered, auditsSealed;

        private VoucherWriteTarget(String tenantCode, long documentId, Long expectedVoucherId,
            VoucherWritePurpose purpose, String sourceCode, Long sourceEventId, Long commandEventId, String sourceNo, String requestId,
            String documentType, Runnable currentValidator, Runnable bindingValidator, Thread owner) {
            this.tenantCode = tenantCode;
            this.documentId = documentId;
            this.expectedVoucherId = expectedVoucherId;
            this.purpose = purpose;
            this.sourceCode = sourceCode;
            this.sourceEventId = sourceEventId;
            this.commandEventId = commandEventId;
            this.sourceNo = sourceNo;
            this.requestId = requestId;
            this.documentType = documentType;
            this.currentValidator = currentValidator;
            this.bindingValidator = bindingValidator;
            this.owner = owner;
        }

        public String tenantCode() { return tenantCode; }
        public long documentId() { return documentId; }
        public Long expectedVoucherId() { return expectedVoucherId; }
        public VoucherWritePurpose purpose() { return purpose; }
        public String sourceCode() { return sourceCode; }
        public Long sourceEventId() { return sourceEventId; }
        public Long commandEventId() { requireCurrent(); return commandEventId; }
        public String sourceNo() { return sourceNo; }
        public String requestId() { return requestId; }
        public String documentType() { return documentType; }
        public void requireCurrent() {
            if (currentValidator == null || owner == null || Thread.currentThread() != owner) {
                throw new TenantLifecycleFenceException("凭证写入目标未绑定当前线程或服务端关系");
            }
            currentValidator.run();
        }

        public void requireBinding() {
            if (bindingValidator == null || owner == null || Thread.currentThread() != owner) throw actionFence();
            bindingValidator.run();
        }

        public void deferAudit(com.fms.audit.TenantExternalVoucherAuditWriter.PreparedAudit audit) {
            requireCurrent();
            if (audit == null || auditsSealed || pendingAudits.contains(audit)) throw actionFence();
            audit.registerFor(this);
            if (!auditSynchronizationRegistered) {
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public int getOrder() { return org.springframework.core.Ordered.LOWEST_PRECEDENCE - 1; }
                        @Override public void beforeCommit(boolean readOnly) {
                            requireBinding();
                            if (readOnly || auditsSealed) throw actionFence();
                            auditsSealed = true;
                            for (var pending : pendingAudits) pending.appendFor(VoucherWriteTarget.this);
                        }
                        @Override public void afterCompletion(int status) {
                            for (var pending : pendingAudits) pending.close();
                            pendingAudits.clear();
                        }
                    });
                auditSynchronizationRegistered = true;
            }
            pendingAudits.add(audit);
        }
        @Override public String toString() { return "VoucherWriteTarget[凭证写入来源不回显]"; }
    }

    /** 仅为一次拒绝建议的新事务重新核验固定辅助值；不携带或复活原数据库Scope。 */
    public static final class AuxiliaryLookupTarget {
        private final VoucherWriteTarget voucherWriteTarget;
        private final long targetValueId;
        private final String dimensionType;
        private final String targetValueCode;
        private final Thread owner;

        private AuxiliaryLookupTarget(VoucherWriteTarget voucherWriteTarget, long targetValueId,
            String dimensionType, String targetValueCode, Thread owner) {
            this.voucherWriteTarget = voucherWriteTarget;
            this.targetValueId = targetValueId;
            this.dimensionType = dimensionType;
            this.targetValueCode = targetValueCode;
            this.owner = owner;
        }

        public String tenantCode() { return voucherWriteTarget.tenantCode(); }
        public long targetValueId() { return targetValueId; }
        public String dimensionType() { return dimensionType; }
        public String targetValueCode() { return targetValueCode; }
        public VoucherWriteTarget voucherWriteTarget() { requireCurrent(); return voucherWriteTarget; }

        public void requireSource(String tenantCode, String sourceCode, String sourceNo, String requestId) {
            requireCurrent();
            if (!java.util.Objects.equals(voucherWriteTarget.tenantCode(), tenantCode)
                || !java.util.Objects.equals(voucherWriteTarget.sourceCode(), sourceCode)
                || !java.util.Objects.equals(voucherWriteTarget.sourceNo(), sourceNo)
                || !java.util.Objects.equals(voucherWriteTarget.requestId(), requestId)) throw actionFence();
        }

        public void requireCurrent() {
            if (owner == null || Thread.currentThread() != owner || voucherWriteTarget == null
                || targetValueId <= 0 || dimensionType == null || dimensionType.isBlank()
                || targetValueCode == null || targetValueCode.isBlank()) {
                throw actionFence();
            }
            voucherWriteTarget.requireCurrent();
        }

        @Override public String toString() { return "AuxiliaryLookupTarget[来源与辅助值身份不回显]"; }
    }

    /** 仅供一次异常重处理的失败事件记录；不持有或复活已回滚的数据库scope。 */
    static final class InternalRecoverySource {
        private final long eventId;
        private final String tenantCode;
        private final String sourceCode;
        private final String sourceNo;
        private final String requestId;
        private final int sourceVersion;
        private final String action;
        private final JwtUserPrincipal operator;
        private Long newlyClaimedEventId;

        private InternalRecoverySource(ExternalRequestEvent event, JwtUserPrincipal operator) {
            this.eventId = event.id();
            this.tenantCode = event.tenantCode();
            this.sourceCode = event.sourceCode();
            this.sourceNo = event.sourceNo();
            this.requestId = event.requestId();
            this.sourceVersion = event.sourceVersion();
            this.action = event.action();
            this.operator = operator;
        }

        String tenantCode() { return tenantCode; }
        String sourceCode() { return sourceCode; }
        String sourceNo() { return sourceNo; }
        String requestId() { return requestId; }
        long eventId() { return eventId; }
        int sourceVersion() { return sourceVersion; }
        Long newlyClaimedEventId() { return newlyClaimedEventId; }

        void validateRequest(ExternalDocumentRequest request) {
            String retryPrefix = "RP-" + eventId + "-";
            if (request == null || request.sourceNo() == null || !sourceNo.equals(request.sourceNo().trim())
                || request.sourceVersion() == null
                || request.sourceVersion() != sourceVersion || !action.equalsIgnoreCase(request.action())
                || (request.source() != null && !request.source().isBlank()
                    && !sourceCode.equals(request.source().trim()))
                || request.requestId() == null || !request.requestId().startsWith(retryPrefix)
                || !request.requestId().substring(retryPrefix.length()).matches("[0-9a-f]{16}")) {
                throw actionFence();
            }
        }

        void requireCurrentOperator() {
            Authentication authentication = currentAuthentication();
            if (authentication.getPrincipal() != operator
                || !tenantCode.equals(operator.tenantCode()) || operator.userId() <= 0) {
                throw actionFence();
            }
        }
    }

    private final ExternalRequestEventRepository requestEvents;
    private final ExternalDocumentAggregateRepository documents;
    private final ExternalDocumentVersionRepository versions;
    private final ExternalVoucherLinkRepository voucherLinks;
    private final ExternalOutboxRepository outbox;
    private final ExternalAttachmentService attachments;
    private final ExternalSecretProtector protector;
    private final ObjectMapper objectMapper;
    private final ExternalCommandFaultInjector faultInjector;
    private final TransactionTemplate conflictTransaction;
    private final TransactionTemplate accountingTransaction;
    private com.fms.auth.PrimaryTransactionContexts accountingTransactions;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;

    @Autowired
    ExternalDocumentCommandService(
        ExternalRequestEventRepository requestEvents,
        ExternalDocumentAggregateRepository documents,
        ExternalDocumentVersionRepository versions,
        ExternalVoucherLinkRepository voucherLinks,
        ExternalOutboxRepository outbox,
        ExternalAttachmentService attachments,
        ExternalSecretProtector protector,
        ObjectMapper objectMapper,
        PlatformTransactionManager transactionManager,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this(requestEvents, documents, versions, voucherLinks, outbox, attachments,
            protector, objectMapper, ExternalCommandFaultInjector.NONE, transactionManager, lifecycleWriteGuard);
    }

    /**
     * 保留非 Spring 单元测试的最小构造兼容；生产 Bean 必须走带生命周期守卫的构造器。
     */
    ExternalDocumentCommandService(
        ExternalRequestEventRepository requestEvents,
        ExternalDocumentAggregateRepository documents,
        ExternalDocumentVersionRepository versions,
        ExternalVoucherLinkRepository voucherLinks,
        ExternalOutboxRepository outbox,
        ExternalAttachmentService attachments,
        ExternalSecretProtector protector,
        ObjectMapper objectMapper,
        PlatformTransactionManager transactionManager
    ) {
        this(requestEvents, documents, versions, voucherLinks, outbox, attachments,
            protector, objectMapper, ExternalCommandFaultInjector.NONE, transactionManager, null);
    }

    ExternalDocumentCommandService(
        ExternalRequestEventRepository requestEvents,
        ExternalDocumentAggregateRepository documents,
        ExternalDocumentVersionRepository versions,
        ExternalVoucherLinkRepository voucherLinks,
        ExternalOutboxRepository outbox,
        ExternalAttachmentService attachments,
        ExternalSecretProtector protector,
        ObjectMapper objectMapper,
        ExternalCommandFaultInjector faultInjector,
        PlatformTransactionManager transactionManager
    ) {
        this(requestEvents, documents, versions, voucherLinks, outbox, attachments,
            protector, objectMapper, faultInjector, transactionManager, null);
    }

    ExternalDocumentCommandService(
        ExternalRequestEventRepository requestEvents,
        ExternalDocumentAggregateRepository documents,
        ExternalDocumentVersionRepository versions,
        ExternalVoucherLinkRepository voucherLinks,
        ExternalOutboxRepository outbox,
        ExternalAttachmentService attachments,
        ExternalSecretProtector protector,
        ObjectMapper objectMapper,
        ExternalCommandFaultInjector faultInjector,
        PlatformTransactionManager transactionManager,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this.requestEvents = requestEvents;
        this.documents = documents;
        this.versions = versions;
        this.voucherLinks = voucherLinks;
        this.outbox = outbox;
        this.attachments = attachments;
        this.protector = protector;
        this.objectMapper = objectMapper;
        this.faultInjector = faultInjector;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.conflictTransaction = new TransactionTemplate(transactionManager);
        this.conflictTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.accountingTransaction = new TransactionTemplate(transactionManager);
        this.accountingTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Autowired
    void setAccountingTransactions(com.fms.auth.PrimaryTransactionContexts accountingTransactions) {
        this.accountingTransactions = accountingTransactions;
    }

    InternalRecoverySource issueInternalRecoverySource(ExternalRequestEvent event, JwtUserPrincipal operator) {
        if (event == null || operator == null || event.id() <= 0
            || !ExternalRequestOutcome.BUSINESS_REJECTED.name().equals(event.outcome())
            || blank(event.tenantCode()) || blank(event.sourceCode()) || blank(event.sourceNo())
            || blank(event.requestId()) || !event.tenantCode().equals(operator.tenantCode())) throw actionFence();
        Authentication authentication = currentAuthentication();
        if (authentication.getPrincipal() != operator) throw actionFence();
        ExternalRequestEvent current = requestEvents.findById(event.id()).orElseThrow(ExternalDocumentCommandService::actionFence);
        if (!sameRecoveryEvent(event, current)) throw actionFence();
        return new InternalRecoverySource(event, operator);
    }

    AuxiliaryLookupTarget issueAuxiliaryLookupTarget(VoucherWriteTarget target, long targetValueId,
        String dimensionType, String targetValueCode) {
        if (target == null || targetValueId <= 0 || dimensionType == null || dimensionType.isBlank()
            || targetValueCode == null || targetValueCode.isBlank()) throw actionFence();
        target.requireCurrent();
        if ((target.purpose() != VoucherWritePurpose.EXTERNAL_WRITE
                && target.purpose() != VoucherWritePurpose.INTERNAL_RESTORE)
            || target.sourceCode() == null || target.sourceCode().isBlank()
            || target.sourceNo() == null || target.sourceNo().isBlank()
            || target.requestId() == null || target.requestId().isBlank()) throw actionFence();
        return new AuxiliaryLookupTarget(target, targetValueId, dimensionType, targetValueCode,
            Thread.currentThread());
    }

    private boolean sameRecoveryEvent(ExternalRequestEvent expected, ExternalRequestEvent current) {
        return current.id() == expected.id()
            && java.util.Objects.equals(current.requestId(), expected.requestId())
            && java.util.Objects.equals(current.tenantCode(), expected.tenantCode())
            && java.util.Objects.equals(current.sourceCode(), expected.sourceCode())
            && java.util.Objects.equals(current.sourceNo(), expected.sourceNo())
            && current.sourceVersion() == expected.sourceVersion()
            && java.util.Objects.equals(current.action(), expected.action())
            && java.util.Objects.equals(current.bodySha256(), expected.bodySha256())
            && java.util.Objects.equals(current.outcome(), expected.outcome())
            && java.util.Objects.equals(current.errorCode(), expected.errorCode());
    }

    ExternalDocumentResponse handleCreate(
        ExternalDocumentRequest request,
        ExternalApiPrincipal principal,
        byte[] rawBody,
        ExternalDocumentAccountingActions accounting
    ) {
        return executeAccountingCommand(() -> handleCreate(prepare(request, principal, rawBody, "create"), accounting));
    }

    private ExternalDocumentResponse executeAccountingCommand(java.util.function.Supplier<ExternalDocumentResponse> command) {
        if (accountingTransactions == null || TransactionSynchronizationManager.isActualTransactionActive()) {
            return accountingTransaction.execute(status -> command.get());
        }
        return accountingTransactions.execute(accountingTransaction, status -> command.get());
    }

    private ExternalDocumentResponse handleCreate(CommandContext context,
        ExternalDocumentAccountingActions accounting) {
        ExternalDocumentRequest request = context.request();
        String tenantCode = context.tenantCode();
        String sourceCode = context.sourceCode();
        lockForVoucherWrite(tenantCode);
        ClaimedAttempt claimed = claimAttempt(context);
        if (claimed.duplicateResponse() != null) return claimed.duplicateResponse();
        ExternalRequestEvent event = claimed.event();
        require(request.sourceVersion() != null && request.sourceVersion() == 1, 4871,
            "create 的 source_version 必须从 1 开始", HttpStatus.CONFLICT);

        ExternalDocumentAggregateRepository.InitialClaim initialClaim = documents.claimInitial(
            tenantCode, sourceCode, request.sourceNo().trim(), 1,
            ExternalDocumentState.ACTIVE.name()
        );
        ExternalDocumentAggregate aggregate = initialClaim.aggregate();
        if (!initialClaim.claimed()) {
            return repeatBusinessCreate(aggregate, context, event);
        }

        attachments.requireAvailable(request.attachmentIds(), tenantCode, sourceCode);
        if (accounting.referenceOnly()) {
            ExternalDocumentVersion version = saveVersion(aggregate.id(), event.id(), context, accounting);
            attachments.link(request.attachmentIds(), tenantCode, sourceCode, version.id());
            ExternalDocumentResponse response = referenceResponse(context, ExternalDocumentState.ACTIVE, false);
            finishAccepted(event, response, aggregate, context);
            return response;
        }
        VoucherWriteTarget writeTarget = writeTarget(aggregate, null, context, request, null, event.id());
        VoucherSnapshot voucher = writeTarget == null ? accounting.createPending() : accounting.createPending(writeTarget);
        require(documents.completeInitialVoucher(aggregate.id(), voucher.voucherId()), 4872,
            "外部单据初始凭证关联失败，请重试", HttpStatus.CONFLICT);
        ExternalDocumentVersion version = saveVersion(aggregate.id(), event.id(), context, accounting);
        voucherLinks.saveVoucherLink(version.id(), voucher.voucherId(), "ORIGINAL");
        attachments.link(request.attachmentIds(), tenantCode, sourceCode, version.id());
        ExternalDocumentResponse response = response(
            context, voucher, ExternalDocumentState.ACTIVE, List.of(voucher.voucherId()), false
        );
        finishAccepted(event, response, aggregate, context);
        return response;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    ExternalDocumentResponse handleInternalReprocess(ExternalDocumentRequest request,
        InternalRecoverySource source, JwtUserPrincipal operator, byte[] rawBody,
        ExternalDocumentAccountingActions accounting) {
        if (source == null || operator == null) throw actionFence();
        source.requireCurrentOperator();
        if (source.operator != operator) throw actionFence();
        source.validateRequest(request);
        CommandContext context = prepareInternal(request, source, operator, rawBody);
        return switch (context.action()) {
            case "CREATE" -> handleCreate(context, accounting);
            case "UPDATE" -> handleUpdate(context, accounting);
            case "CANCEL" -> handleCancel(context, accounting);
            default -> throw new BusinessException(4825, "action 仅支持 create、update 或 cancel", HttpStatus.BAD_REQUEST);
        };
    }

    @Transactional(readOnly = true)
    ExternalDocumentResponse status(
        ExternalApiPrincipal principal,
        String sourceNo,
        ExternalDocumentAccountingActions accounting
    ) {
        ExternalDocumentAggregate aggregate = requireAggregate(principal, sourceNo);
        ExternalDocumentVersion version = versions.find(aggregate.id(), aggregate.currentVersion())
            .orElseThrow(() -> new BusinessException(4875, "外部单据当前版本不存在", HttpStatus.CONFLICT));
        ExternalRequestEvent event = requestEvents.findById(version.requestEventId())
            .orElseThrow(() -> new BusinessException(4875, "外部单据请求链不完整", HttpStatus.CONFLICT));
        ExternalDocumentResponse saved = readResponse(event.responseJson());
        if (aggregate.currentVoucherId() == null) {
            return new ExternalDocumentResponse(
                0L, "", "", saved.statusName(), false,
                aggregate.sourceCode(), aggregate.sourceNo(), aggregate.currentVersion(), saved.details(),
                saved.dimensions(), saved.attachments(), saved.requestId(), ExternalRequestOutcome.ACCEPTED,
                ExternalDocumentState.valueOf(aggregate.documentStatus()), saved.accountingStatus(), List.of()
            );
        }
        VoucherSnapshot voucher = readExternalVoucher(
            aggregate, version, VoucherReadPurpose.EXTERNAL_STATUS, principal, accounting
        );
        List<Long> chain = voucherLinks.findByDocumentVersionId(version.id()).stream()
            .map(ExternalVoucherLinkRepository.ExternalVoucherLink::voucherId)
            .toList();
        return new ExternalDocumentResponse(
            voucher.voucherId(), voucher.businessNo(), voucher.voucherNo(), voucher.status(), false,
            aggregate.sourceCode(), aggregate.sourceNo(), aggregate.currentVersion(), saved.details(),
            saved.dimensions(), saved.attachments(), saved.requestId(), ExternalRequestOutcome.ACCEPTED,
            ExternalDocumentState.valueOf(aggregate.documentStatus()), voucher.status(), chain
        );
    }

    ExternalDocumentResponse handleUpdate(
        ExternalDocumentRequest request,
        ExternalApiPrincipal principal,
        byte[] rawBody,
        ExternalDocumentAccountingActions accounting
    ) {
        return executeAccountingCommand(() -> handleUpdate(prepare(request, principal, rawBody, "update"), accounting));
    }

    private ExternalDocumentResponse handleUpdate(CommandContext context,
        ExternalDocumentAccountingActions accounting) {
        ExternalDocumentRequest request = context.request();
        String tenantCode = context.tenantCode();
        String sourceCode = context.sourceCode();
        lockForVoucherWrite(tenantCode);
        ClaimedAttempt claimed = claimAttempt(context);
        if (claimed.duplicateResponse() != null) return claimed.duplicateResponse();
        ExternalRequestEvent event = claimed.event();
        ExternalDocumentAggregate aggregate = requireAggregateForUpdate(tenantCode, sourceCode, request.sourceNo());
        requireExternallyManaged(aggregate);
        requireNextVersion(aggregate, request.sourceVersion());
        requireMutable(aggregate);
        requireUpdateTypeUnchanged(aggregate, request, accounting);
        attachments.requireAvailable(request.attachmentIds(), tenantCode, sourceCode);

        if (accounting.referenceOnly()) {
            ExternalDocumentVersion version = saveVersion(aggregate.id(), event.id(), context, accounting);
            attachments.link(request.attachmentIds(), tenantCode, sourceCode, version.id());
            boolean advanced = documents.compareAndSetVersion(
                aggregate.id(), aggregate.currentVersion(), request.sourceVersion(),
                ExternalDocumentState.ACTIVE.name(), null
            );
            require(advanced, 4872, "外部单据版本并发冲突，请重新查询当前版本", HttpStatus.CONFLICT);
            ExternalDocumentResponse response = referenceResponse(context, ExternalDocumentState.ACTIVE, false);
            finishAccepted(event, response, aggregate, context);
            return response;
        }

        ExternalDocumentVersion currentVersion = versions.find(aggregate.id(), aggregate.currentVersion())
            .orElseThrow(() -> new BusinessException(4875, "外部单据当前版本不存在", HttpStatus.CONFLICT));
        VoucherSnapshot original = readVoucherForCommand(aggregate, currentVersion, context, accounting);
        VoucherWriteTarget writeTarget = writeTarget(aggregate, currentVersion, context, request, aggregate.currentVoucherId(), event.id());
        VoucherSnapshot current;
        ExternalDocumentState nextState;
        List<VoucherSnapshot> lineage = new ArrayList<>();
        lineage.add(original);
        List<String> linkTypes = new ArrayList<>();
        linkTypes.add("ORIGINAL");

        if (isPosted(original)) {
            VoucherSnapshot reversal = writeTarget == null
                ? accounting.createReversal(original.voucherId()) : accounting.createReversal(writeTarget);
            faultInjector.hit(ExternalCommandFaultPoint.AFTER_REVERSAL);
            VoucherSnapshot replacement = writeTarget == null
                ? accounting.createReplacement() : accounting.createReplacement(writeTarget);
            faultInjector.hit(ExternalCommandFaultPoint.AFTER_REPLACEMENT);
            lineage.add(reversal);
            lineage.add(replacement);
            linkTypes.add("REVERSAL");
            linkTypes.add("REPLACEMENT");
            current = replacement;
            nextState = ExternalDocumentState.CHANGE_PENDING;
        } else {
            current = writeTarget == null
                ? accounting.update(original.voucherId()) : accounting.update(writeTarget);
            nextState = ExternalDocumentState.ACTIVE;
        }

        ExternalDocumentVersion version = saveVersion(aggregate.id(), event.id(), context, accounting);
        for (int index = 0; index < lineage.size(); index++) {
            voucherLinks.saveVoucherLink(version.id(), lineage.get(index).voucherId(), linkTypes.get(index));
        }
        attachments.link(request.attachmentIds(), tenantCode, sourceCode, version.id());
        boolean advanced = documents.compareAndSetVersion(
            aggregate.id(), aggregate.currentVersion(), request.sourceVersion(), nextState.name(), current.voucherId()
        );
        require(advanced, 4872, "外部单据版本并发冲突，请重新查询当前版本", HttpStatus.CONFLICT);
        ExternalDocumentResponse response = response(
            context, current, nextState, lineage.stream().map(VoucherSnapshot::voucherId).toList(), false
        );
        finishAccepted(event, response, aggregate, context);
        return response;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    ExternalDocumentResponse handleCancel(
        ExternalDocumentRequest request,
        ExternalApiPrincipal principal,
        byte[] rawBody,
        ExternalDocumentAccountingActions accounting
    ) {
        return handleCancel(prepare(request, principal, rawBody, "cancel"), accounting);
    }

    private ExternalDocumentResponse handleCancel(CommandContext context,
        ExternalDocumentAccountingActions accounting) {
        ExternalDocumentRequest request = context.request();
        String tenantCode = context.tenantCode();
        String sourceCode = context.sourceCode();
        lockForVoucherWrite(tenantCode);
        ClaimedAttempt claimed = claimAttempt(context);
        if (claimed.duplicateResponse() != null) return claimed.duplicateResponse();
        ExternalRequestEvent event = claimed.event();
        ExternalDocumentAggregate aggregate = requireAggregateForUpdate(tenantCode, sourceCode, request.sourceNo());
        requireExternallyManaged(aggregate);
        requireNextVersion(aggregate, request.sourceVersion());
        requireMutable(aggregate);
        attachments.requireAvailable(request.attachmentIds(), tenantCode, sourceCode);

        if (aggregate.currentVoucherId() == null) {
            ExternalDocumentVersion version = saveVersion(aggregate.id(), event.id(), context, accounting);
            attachments.link(request.attachmentIds(), tenantCode, sourceCode, version.id());
            boolean advanced = documents.compareAndSetVersion(
                aggregate.id(), aggregate.currentVersion(), request.sourceVersion(),
                ExternalDocumentState.CANCELLED.name(), null
            );
            require(advanced, 4872, "外部单据版本并发冲突，请重新查询当前版本", HttpStatus.CONFLICT);
            ExternalDocumentResponse response = referenceResponse(context, ExternalDocumentState.CANCELLED, false);
            finishAccepted(event, response, aggregate, context);
            return response;
        }

        ExternalDocumentVersion currentVersion = versions.find(aggregate.id(), aggregate.currentVersion())
            .orElseThrow(() -> new BusinessException(4875, "外部单据当前版本不存在", HttpStatus.CONFLICT));
        VoucherSnapshot original = readVoucherForCommand(aggregate, currentVersion, context, accounting);
        VoucherWriteTarget writeTarget = writeTarget(aggregate, currentVersion, context, request, aggregate.currentVoucherId(), event.id());
        VoucherSnapshot current;
        ExternalDocumentState nextState;
        List<VoucherSnapshot> lineage = new ArrayList<>();
        lineage.add(original);
        List<String> linkTypes = new ArrayList<>();
        linkTypes.add("ORIGINAL");

        if (isPosted(original)) {
            VoucherSnapshot reversal = writeTarget == null
                ? accounting.createReversal(original.voucherId()) : accounting.createReversal(writeTarget);
            faultInjector.hit(ExternalCommandFaultPoint.AFTER_REVERSAL);
            lineage.add(reversal);
            linkTypes.add("REVERSAL");
            current = reversal;
            nextState = ExternalDocumentState.CANCEL_PENDING;
        } else {
            current = writeTarget == null
                ? accounting.voidVoucher(original.voucherId()) : accounting.voidVoucher(writeTarget);
            nextState = ExternalDocumentState.CANCELLED;
        }

        ExternalDocumentVersion version = saveVersion(aggregate.id(), event.id(), context, accounting);
        for (int index = 0; index < lineage.size(); index++) {
            voucherLinks.saveVoucherLink(version.id(), lineage.get(index).voucherId(), linkTypes.get(index));
        }
        boolean advanced = documents.compareAndSetVersion(
            aggregate.id(), aggregate.currentVersion(), request.sourceVersion(), nextState.name(), current.voucherId()
        );
        require(advanced, 4872, "外部单据版本并发冲突，请重新查询当前版本", HttpStatus.CONFLICT);
        ExternalDocumentResponse response = response(
            context, current, nextState, lineage.stream().map(VoucherSnapshot::voucherId).toList(), false
        );
        finishAccepted(event, response, aggregate, context);
        return response;
    }

    @Transactional
    void markManualModified(long voucherId, String tenantCode) {
        lockForWrite(tenantCode);
        ExternalDocumentAggregate aggregate = documents.findByVoucherId(voucherId, tenantCode).orElse(null);
        if (aggregate != null && !"MANUAL_TAKEOVER".equals(aggregate.managementMode())) {
            documents.updateManagement(aggregate.id(), "EXTERNAL_MANAGED", ExternalDocumentState.MANUAL_CONFLICT.name());
        }
    }

    @Transactional
    void takeOver(long documentId, String tenantCode) {
        lockForWrite(tenantCode);
        ExternalDocumentAggregate aggregate = requireDocument(documentId, tenantCode);
        require(!ExternalDocumentState.CANCELLED.name().equals(aggregate.documentStatus()), 4876,
            "已撤销外部单据不能人工接管", HttpStatus.CONFLICT);
        String takeover = ExternalDocumentState.MANUAL_TAKEOVER.name();
        if (takeover.equals(aggregate.managementMode()) && takeover.equals(aggregate.documentStatus())) return;
        if (!documents.updateManagement(documentId, takeover, takeover)) {
            throw new TenantLifecycleFenceException("外部单据人工接管未写入唯一目标");
        }
    }

    @Transactional
    void restoreExternalManagement(long documentId, String tenantCode) {
        lockForWrite(tenantCode);
        throw new BusinessException(
            4876, "恢复外部管理必须从最新已受理快照重建凭证", HttpStatus.CONFLICT
        );
    }

    @Transactional
    RestoreSource prepareRestoreSource(long documentId, String tenantCode) {
        lockForWrite(tenantCode);
        return loadLatestAcceptedRestoreSource(documentId, tenantCode, true);
    }

    private RestoreSource loadLatestAcceptedRestoreSource(long documentId, String tenantCode, boolean bindTarget) {
        ExternalDocumentAggregate aggregate = requireDocument(documentId, tenantCode);
        require(!ExternalDocumentState.CANCELLED.name().equals(aggregate.documentStatus()), 4876,
            "已撤销外部单据不能恢复外部管理", HttpStatus.CONFLICT);
        ExternalDocumentVersion version = versions.find(aggregate.id(), aggregate.currentVersion())
            .orElseThrow(() -> new BusinessException(4875, "外部单据当前版本链不完整", HttpStatus.CONFLICT));
        ExternalRequestEvent event = requestEvents.findById(version.requestEventId())
            .filter(item -> ExternalRequestOutcome.ACCEPTED.name().equals(item.outcome()))
            .orElseThrow(() -> new BusinessException(4875, "最新外部单据版本没有已受理请求", HttpStatus.CONFLICT));
        try {
            ExternalDocumentRequest decoded = objectMapper.readValue(version.normalizedPayload(), ExternalDocumentRequest.class);
            ExternalDocumentRequest request = new ExternalDocumentRequest(
                decoded.source(), decoded.sourceNo(), decoded.action(), decoded.documentType(), decoded.bizDate(),
                decoded.amount(), decoded.taxAmount(), decoded.summary(), decoded.sourceVersion(), decoded.details(),
                decoded.dimensions(), List.of(), event.requestId(), decoded.schemaVersion(), decoded.currency(),
                decoded.attachmentIds(), decoded.cancelReason(), decoded.customFields()
            );
            VoucherReadTarget target = bindTarget && aggregate.currentVoucherId() != null
                ? internalVoucherReadTarget(aggregate, version, VoucherReadPurpose.INTERNAL_RESTORE)
                : null;
            VoucherWriteTarget writeTarget = bindTarget && aggregate.currentVoucherId() != null
                ? internalVoucherWriteTarget(aggregate, version, request)
                : null;
            return new RestoreSource(
                aggregate, version.id(), request, version.ruleSnapshot(), version.mappingSnapshot(), target, writeTarget
            );
        } catch (JsonProcessingException exception) {
            throw new BusinessException(4875, "最新已受理外部单据快照无法读取", HttpStatus.CONFLICT);
        }
    }

    @Transactional
    void restoreExternalManagement(
        long documentId,
        String tenantCode,
        ExternalDocumentAccountingActions accounting
    ) {
        if (lifecycleWriteGuard != null) {
            throw new TenantLifecycleFenceException("生产恢复必须先在外层写事务锁定并准备凭证读取目标");
        }
        lockForWrite(tenantCode);
        RestoreSource source = loadLatestAcceptedRestoreSource(documentId, tenantCode, false);
        restoreExternalManagement(source, accounting);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    void restoreExternalManagement(RestoreSource source, ExternalDocumentAccountingActions accounting) {
        if (source == null || accounting == null) throw new TenantLifecycleFenceException("恢复来源未绑定");
        if (source.aggregate().currentVoucherId() != null) {
            lockForVoucherWrite(source.aggregate().tenantCode());
        }
        ExternalDocumentAggregate aggregate = source.aggregate();
        Long currentVoucherId = aggregate.currentVoucherId();
        if (currentVoucherId == null) {
            require(accounting.referenceOnly(), 4876, "外部业务参考单据不能在恢复时生成凭证", HttpStatus.CONFLICT);
        } else {
            require(!accounting.referenceOnly(), 4876, "会计单据恢复时必须重建凭证", HttpStatus.CONFLICT);
            VoucherReadTarget target = source.voucherReadTarget();
            VoucherWriteTarget writeTarget = source.voucherWriteTarget();
            VoucherSnapshot original = target == null
                ? accounting.detail(currentVoucherId)
                : accounting.detail(target);
            VoucherSnapshot restored;
            if (isPosted(original)) {
                VoucherSnapshot reversal = writeTarget == null
                    ? accounting.createReversal(original.voucherId()) : accounting.createReversal(writeTarget);
                VoucherSnapshot replacement = writeTarget == null
                    ? accounting.createReplacement() : accounting.createReplacement(writeTarget);
                voucherLinks.saveVoucherLink(source.documentVersionId(), reversal.voucherId(), "RESTORE_REV");
                voucherLinks.saveVoucherLink(source.documentVersionId(), replacement.voucherId(), "RESTORE_NEW");
                restored = replacement;
            } else {
                restored = writeTarget == null
                    ? accounting.update(original.voucherId()) : accounting.update(writeTarget);
            }
            boolean restoredVersion = documents.compareAndSetVersion(
                aggregate.id(), aggregate.currentVersion(), aggregate.currentVersion(),
                ExternalDocumentState.ACTIVE.name(), restored.voucherId()
            );
            require(restoredVersion, 4872, "恢复外部管理时单据版本发生并发变化", HttpStatus.CONFLICT);
        }
        require(
            documents.updateManagement(aggregate.id(), "EXTERNAL_MANAGED", ExternalDocumentState.ACTIVE.name()),
            4872, "恢复外部管理状态失败", HttpStatus.CONFLICT
        );
    }

    private void lockForWrite(String tenantCode) {
        if (lifecycleWriteGuard != null) {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }

    private void lockForVoucherWrite(String tenantCode) {
        if (lifecycleWriteGuard != null) {
            lifecycleWriteGuard.lockForExclusiveEnabledTenant(tenantCode);
        }
    }

    private CommandContext prepare(
        ExternalDocumentRequest request,
        ExternalApiPrincipal principal,
        byte[] rawBody,
        String expectedAction
    ) {
        require(request != null, 4870, "外部单据请求不能为空", HttpStatus.BAD_REQUEST);
        require(principal != null, 4870, "外部接入身份不能为空", HttpStatus.UNAUTHORIZED);
        return prepare(request, principal.tenantCode(), principal.source(), principal, null,
            null, rawBody, expectedAction);
    }

    private CommandContext prepareInternal(ExternalDocumentRequest request,
        InternalRecoverySource source, JwtUserPrincipal operator, byte[] rawBody) {
        require(request != null && operator != null && source != null,
            4870, "异常重处理身份或来源不能为空", HttpStatus.UNAUTHORIZED);
        source.requireCurrentOperator();
        if (source.operator != operator) throw actionFence();
        source.validateRequest(request);
        String action = request.action() == null ? "" : request.action().trim().toLowerCase(Locale.ROOT);
        if (!Set.of("create", "update", "cancel").contains(action)) {
            throw new BusinessException(4825, "action 仅支持 create、update 或 cancel", HttpStatus.BAD_REQUEST);
        }
        return prepare(request, source.tenantCode(), source.sourceCode(), null, operator, source, rawBody, action);
    }

    private CommandContext prepare(ExternalDocumentRequest request, String tenantCode, String sourceCode,
        ExternalApiPrincipal principal, JwtUserPrincipal internalActor, InternalRecoverySource recoverySource,
        byte[] rawBody,
        String expectedAction) {
        require(!blank(tenantCode) && !blank(sourceCode), 4870,
            "外部单据租户或来源不能为空", HttpStatus.UNAUTHORIZED);
        require(!blank(request.requestId()) && request.requestId().trim().length() <= 64, 4870,
            "request_id 不能为空且不能超过 64 个字符", HttpStatus.BAD_REQUEST);
        require(!blank(request.sourceNo()) && request.sourceNo().trim().length() <= 128, 4870,
            "source_no 不能为空且不能超过 128 个字符", HttpStatus.BAD_REQUEST);
        require(!blank(request.action()) && expectedAction.equals(request.action().trim().toLowerCase(Locale.ROOT)), 4870,
            "action 与接口操作不一致", HttpStatus.BAD_REQUEST);
        require(blank(request.source()) || sourceCode.equals(request.source().trim()), 4870,
            "source 必须与当前接入来源一致", HttpStatus.FORBIDDEN);
        require(request.sourceVersion() != null && request.sourceVersion() > 0, 4870,
            "source_version 必须为正整数", HttpStatus.BAD_REQUEST);
        if ("cancel".equals(expectedAction)) {
            require(!blank(request.cancelReason()), 4870, "cancel_reason 不能为空", HttpStatus.BAD_REQUEST);
        } else {
            require(!blank(request.documentType()), 4870, "doc_type 不能为空", HttpStatus.BAD_REQUEST);
            require(request.bizDate() != null, 4870, "biz_date 不能为空", HttpStatus.BAD_REQUEST);
            require(request.amount() != null, 4870, "amount 不能为空", HttpStatus.BAD_REQUEST);
            require(request.schemaVersion() != null && request.schemaVersion() > 0, 4870,
                "schema_version 必须为正整数", HttpStatus.BAD_REQUEST);
            require("CNY".equals(request.currency()), 4870, "当前仅支持 CNY 币种", HttpStatus.BAD_REQUEST);
            validateBusinessPayload(request);
        }
        require(request.attachments().isEmpty(), 4870,
            "附件只能通过 attachment_ids 引用，禁止提交 URL 附件对象", HttpStatus.BAD_REQUEST);
        byte[] exactBody = rawBody == null || rawBody.length == 0 ? writeBytes(request) : rawBody.clone();
        return new CommandContext(
            request,
            principal,
            tenantCode,
            sourceCode,
            internalActor,
            recoverySource,
            exactBody,
            sha256(exactBody),
            normalizedBusinessPayload(request),
            expectedAction.toUpperCase(Locale.ROOT)
        );
    }

    private void validateBusinessPayload(ExternalDocumentRequest request) {
        require(request.amount().compareTo(BigDecimal.ZERO) > 0, 4870,
            "amount 必须大于 0", HttpStatus.BAD_REQUEST);
        require(decimalScale(request.amount()) <= 2, 4870,
            "amount 最多保留 2 位小数", HttpStatus.BAD_REQUEST);
        BigDecimal taxAmount = request.taxAmount() == null ? BigDecimal.ZERO : request.taxAmount();
        require(taxAmount.compareTo(BigDecimal.ZERO) >= 0, 4870,
            "tax_amount 不能为负数", HttpStatus.BAD_REQUEST);
        require(taxAmount.compareTo(request.amount()) <= 0, 4870,
            "tax_amount 不能大于 amount", HttpStatus.BAD_REQUEST);
        require(decimalScale(taxAmount) <= 2, 4870,
            "tax_amount 最多保留 2 位小数", HttpStatus.BAD_REQUEST);

        Set<String> lineNumbers = new HashSet<>();
        for (ExternalDocumentDetail detail : request.details()) {
            require(detail != null && !blank(detail.lineNo()), 4870,
                "每条明细的 line_no 不能为空", HttpStatus.BAD_REQUEST);
            String lineNo = detail.lineNo().trim();
            require(lineNo.length() <= 64, 4870,
                "line_no 不能超过 64 个字符", HttpStatus.BAD_REQUEST);
            require(lineNumbers.add(lineNo), 4870,
                "同一单据的 line_no 不能重复：" + lineNo, HttpStatus.BAD_REQUEST);
            if (detail.amount() != null) {
                require(detail.amount().compareTo(BigDecimal.ZERO) >= 0, 4870,
                    "明细 amount 不能为负数", HttpStatus.BAD_REQUEST);
                require(decimalScale(detail.amount()) <= 2, 4870,
                    "明细 amount 最多保留 2 位小数", HttpStatus.BAD_REQUEST);
            }
            if (detail.quantity() != null) {
                require(detail.quantity().compareTo(BigDecimal.ZERO) > 0, 4870,
                    "明细 quantity 必须大于 0", HttpStatus.BAD_REQUEST);
                require(decimalScale(detail.quantity()) <= 6, 4870,
                    "明细 quantity 最多保留 6 位小数", HttpStatus.BAD_REQUEST);
            }
            if (detail.unitPrice() != null) {
                require(detail.unitPrice().compareTo(BigDecimal.ZERO) >= 0, 4870,
                    "明细 unit_price 不能为负数", HttpStatus.BAD_REQUEST);
                require(decimalScale(detail.unitPrice()) <= 6, 4870,
                    "明细 unit_price 最多保留 6 位小数", HttpStatus.BAD_REQUEST);
            }
        }
    }

    private int decimalScale(BigDecimal value) {
        return Math.max(0, value.stripTrailingZeros().scale());
    }

    private ExternalDocumentResponse repeatBusinessCreate(
        ExternalDocumentAggregate aggregate,
        CommandContext context,
        ExternalRequestEvent event
    ) {
        require(aggregate.currentVersion() == 1, 4874,
            "相同来源单号已存在，请使用 current + 1 版本执行 update", HttpStatus.CONFLICT);
        ExternalDocumentVersion version = versions.find(aggregate.id(), 1).orElse(null);
        ExternalRequestEvent original;
        if (version == null) {
            RepeatBusinessSnapshot committed = conflictTransaction.execute(status ->
                readRepeatBusinessSnapshot(aggregate.id())
            );
            version = committed.version();
            original = committed.event();
        } else {
            original = requestEvents.findById(version.requestEventId()).orElse(null);
            if (original == null) {
                ExternalDocumentVersion observedVersion = version;
                original = conflictTransaction.execute(status -> requestEvents.findById(
                    observedVersion.requestEventId()
                ).orElseThrow(() -> new BusinessException(4875, "外部单据请求链不完整", HttpStatus.CONFLICT)));
            }
        }
        require(jsonEquivalent(version.normalizedPayload(), context.normalizedPayload()), 4874,
            "相同来源单号和版本的正文不一致，请使用下一版本 update", HttpStatus.CONFLICT);
        ExternalDocumentResponse response = readResponse(original.responseJson()).asDuplicate();
        requestEvents.saveResponse(event.id(), ExternalRequestOutcome.ACCEPTED.name(), writeJson(response), null);
        return response;
    }

    private RepeatBusinessSnapshot readRepeatBusinessSnapshot(long documentId) {
        ExternalDocumentVersion version = versions.find(documentId, 1).orElseThrow(() ->
            new BusinessException(4875, "外部单据版本链不完整", HttpStatus.CONFLICT));
        ExternalRequestEvent event = requestEvents.findById(version.requestEventId()).orElseThrow(() ->
            new BusinessException(4875, "外部单据请求链不完整", HttpStatus.CONFLICT));
        return new RepeatBusinessSnapshot(version, event);
    }

    private record RepeatBusinessSnapshot(ExternalDocumentVersion version, ExternalRequestEvent event) {
    }

    private ClaimedAttempt claimAttempt(CommandContext context) {
        byte[] encryptedBody = protector.protect(context.rawBody());
        try {
            AttemptClaim claim = requestEvents.claimAttempt(new ExternalRequestAttempt(
                context.request().requestId().trim(),
                context.tenantCode(),
                context.sourceCode(),
                context.request().sourceNo().trim(),
                context.request().sourceVersion(),
                context.action(),
                context.bodySha256(),
                encryptedBody
            ));
            ExternalRequestEvent event = claim.event();
            requireSameRequestIdentity(event, context);
            require(java.util.Objects.equals(event.bodySha256(), context.bodySha256()), 4873,
                "相同 request_id 的请求正文不一致", HttpStatus.CONFLICT);
            if (claim.claimed() && context.recoverySource() != null) {
                context.recoverySource().newlyClaimedEventId = event.id();
            }
            if (claim.claimed() || ExternalRequestOutcome.TECHNICAL_FAILED.name().equals(event.outcome())) {
                return new ClaimedAttempt(event, null);
            }
            require(ExternalRequestOutcome.ACCEPTED.name().equals(event.outcome()) && !blank(event.responseJson()), 4873,
                "相同 request_id 尚无可复用的成功结果", HttpStatus.CONFLICT);
            return new ClaimedAttempt(event, readResponse(event.responseJson()).asDuplicate());
        } finally {
            java.util.Arrays.fill(encryptedBody, (byte) 0);
        }
    }

    private record ClaimedAttempt(ExternalRequestEvent event, ExternalDocumentResponse duplicateResponse) {
    }

    private void requireSameRequestIdentity(ExternalRequestEvent existing, CommandContext context) {
        ExternalDocumentRequest request = context.request();
        boolean sameIdentity = java.util.Objects.equals(existing.tenantCode(), context.tenantCode())
            && java.util.Objects.equals(existing.sourceCode(), context.sourceCode())
            && java.util.Objects.equals(existing.sourceNo(), request.sourceNo().trim())
            && existing.sourceVersion() == request.sourceVersion()
            && java.util.Objects.equals(existing.action(), context.action());
        require(sameIdentity, 4873, "相同 request_id 的请求身份不一致", HttpStatus.CONFLICT);
    }

    private ExternalDocumentVersion saveVersion(
        long documentId,
        long requestEventId,
        CommandContext context,
        ExternalDocumentAccountingActions accounting
    ) {
        ExternalDocumentRequest request = context.request();
        ExternalDocumentVersion prior = "CANCEL".equals(context.action())
            ? versions.find(documentId, request.sourceVersion() - 1).orElseThrow(() ->
                new BusinessException(4875, "撤销前一版本不存在", HttpStatus.CONFLICT))
            : null;
        return versions.save(new ExternalDocumentVersionDraft(
            documentId,
            request.sourceVersion(),
            requestEventId,
            prior == null ? request.documentType().trim() : prior.documentType(),
            prior == null ? request.schemaVersion() : prior.schemaVersion(),
            prior == null ? request.bizDate() : prior.businessDate(),
            prior == null ? request.amount() : prior.amount(),
            prior == null
                ? (request.taxAmount() == null ? BigDecimal.ZERO : request.taxAmount())
                : prior.taxAmount(),
            context.normalizedPayload(),
            prior == null ? writeJson(accounting.ruleSnapshot()) : prior.ruleSnapshot(),
            prior == null ? writeJson(accounting.subjectSnapshot()) : prior.subjectSnapshot(),
            prior == null ? writeJson(accounting.mappingSnapshot()) : prior.mappingSnapshot()
        ));
    }

    private void finishAccepted(
        ExternalRequestEvent event,
        ExternalDocumentResponse response,
        ExternalDocumentAggregate aggregate,
        CommandContext context
    ) {
        faultInjector.hit(ExternalCommandFaultPoint.BEFORE_REQUEST_RESPONSE);
        requestEvents.saveResponse(event.id(), ExternalRequestOutcome.ACCEPTED.name(), writeJson(response), null);
        faultInjector.hit(ExternalCommandFaultPoint.BEFORE_OUTBOX);
        outbox.enqueue(
            context.tenantCode(),
            "external-document:" + context.tenantCode() + ":" + context.sourceCode() + ":" +
                context.request().sourceNo().trim() + ":" + context.request().sourceVersion() + ":" + context.action(),
            "EXTERNAL_DOCUMENT_ACCEPTED",
            "{\"documentId\":" + aggregate.id() + ",\"requestId\":" + quote(context.request().requestId().trim()) + "}"
        );
    }

    private ExternalDocumentResponse response(
        CommandContext context,
        VoucherSnapshot voucher,
        ExternalDocumentState state,
        List<Long> voucherChain,
        boolean duplicate
    ) {
        ExternalDocumentRequest request = context.request();
        return new ExternalDocumentResponse(
            voucher.voucherId(),
            voucher.businessNo(),
            voucher.voucherNo(),
            voucher.status(),
            duplicate,
            context.sourceCode(),
            request.sourceNo().trim(),
            request.sourceVersion(),
            request.details(),
            request.dimensions(),
            request.attachments(),
            request.requestId().trim(),
            ExternalRequestOutcome.ACCEPTED,
            state,
            voucher.status(),
            voucherChain
        );
    }

    private ExternalDocumentResponse referenceResponse(
        CommandContext context,
        ExternalDocumentState state,
        boolean duplicate
    ) {
        ExternalDocumentRequest request = context.request();
        return new ExternalDocumentResponse(
            0L, "", "", "仅业务参考", duplicate,
            context.sourceCode(), request.sourceNo().trim(), request.sourceVersion(),
            request.details(), request.dimensions(), request.attachments(), request.requestId().trim(),
            ExternalRequestOutcome.ACCEPTED, state, "仅业务参考", List.of()
        );
    }

    private ExternalDocumentAggregate requireAggregate(ExternalApiPrincipal principal, String sourceNo) {
        return documents.findAggregate(principal.tenantCode(), principal.source(), sourceNo.trim())
            .orElseThrow(() -> new BusinessException(4875, "外部单据不存在", HttpStatus.NOT_FOUND));
    }

    private ExternalDocumentAggregate requireAggregateForUpdate(String tenantCode, String sourceCode, String sourceNo) {
        java.util.Optional<ExternalDocumentAggregate> found = documents.findAggregateForUpdate(
            tenantCode, sourceCode, sourceNo.trim()
        );
        if (found == null) {
            found = documents.findAggregate(tenantCode, sourceCode, sourceNo.trim());
        }
        return found.orElseThrow(() -> new BusinessException(4875, "外部单据不存在", HttpStatus.NOT_FOUND));
    }

    private ExternalDocumentAggregate requireDocument(long documentId, String tenantCode) {
        ExternalDocumentAggregate aggregate = documents.findById(documentId)
            .orElseThrow(() -> new BusinessException(4875, "外部单据不存在", HttpStatus.NOT_FOUND));
        require(aggregate.tenantCode().equals(tenantCode), 4877, "无权操作其他企业外部单据", HttpStatus.FORBIDDEN);
        return aggregate;
    }

    private void requireExternallyManaged(ExternalDocumentAggregate aggregate) {
        if ("MANUAL_TAKEOVER".equals(aggregate.managementMode())) {
            throw new BusinessException(4878, "外部单据已由财务主管人工接管", HttpStatus.CONFLICT);
        }
        if (ExternalDocumentState.MANUAL_CONFLICT.name().equals(aggregate.documentStatus())) {
            throw new BusinessException(4879, "外部单据对应凭证已被人工修改，请处理冲突", HttpStatus.CONFLICT);
        }
        if (!"EXTERNAL_MANAGED".equals(aggregate.managementMode())) {
            conflictTransaction.executeWithoutResult(status ->
                documents.updateManagement(aggregate.id(), "EXTERNAL_MANAGED", ExternalDocumentState.MANUAL_CONFLICT.name())
            );
            throw new BusinessException(4879, "外部单据对应凭证已被人工修改，请处理冲突", HttpStatus.CONFLICT);
        }
    }

    private void requireNextVersion(ExternalDocumentAggregate aggregate, Integer incomingVersion) {
        require(incomingVersion != null && incomingVersion == aggregate.currentVersion() + 1, 4872,
            "source_version 必须严格等于 current + 1", HttpStatus.CONFLICT);
    }

    private void requireMutable(ExternalDocumentAggregate aggregate) {
        require(!ExternalDocumentState.CANCELLED.name().equals(aggregate.documentStatus()), 4880,
            "已撤销外部单据是终态，重新发生业务必须使用新来源单号", HttpStatus.CONFLICT);
    }

    private void requireUpdateTypeUnchanged(
        ExternalDocumentAggregate aggregate,
        ExternalDocumentRequest request,
        ExternalDocumentAccountingActions accounting
    ) {
        ExternalDocumentVersion current = versions.find(aggregate.id(), aggregate.currentVersion())
            .orElseThrow(() -> new BusinessException(4875, "外部单据当前版本不存在", HttpStatus.CONFLICT));
        require(current.documentType().equals(request.documentType().trim()), 4881,
            "同一外部单据版本链不允许变更 doc_type，请使用新来源单号", HttpStatus.CONFLICT);
        boolean existingReferenceOnly = aggregate.currentVoucherId() == null;
        require(existingReferenceOnly == accounting.referenceOnly(), 4881,
            "同一外部单据版本链不允许变更会计影响，请使用新来源单号", HttpStatus.CONFLICT);
    }

    private long requireVoucher(ExternalDocumentAggregate aggregate) {
        if (aggregate.currentVoucherId() == null) {
            throw new BusinessException(4875, "外部单据凭证链不完整", HttpStatus.CONFLICT);
        }
        return aggregate.currentVoucherId();
    }

    private VoucherReadTarget currentVoucherReadTarget(ExternalDocumentAggregate aggregate,
        ExternalDocumentVersion version, VoucherReadPurpose purpose, ExternalApiPrincipal principal) {
        if (purpose != VoucherReadPurpose.EXTERNAL_STATUS && purpose != VoucherReadPurpose.EXTERNAL_WRITE) {
            throw new TenantLifecycleFenceException("外部凭证读取用途无效");
        }
        if (aggregate == null || version == null || principal == null || aggregate.id() <= 0
            || !aggregate.tenantCode().equals(principal.tenantCode())
            || !aggregate.sourceCode().equals(principal.source())
            || version.documentId() != aggregate.id() || version.sourceVersion() != aggregate.currentVersion()) {
            throw new TenantLifecycleFenceException("凭证读取目标与当前外部单据不一致");
        }
        ExternalCredentialScope requiredScope = purpose == VoucherReadPurpose.EXTERNAL_STATUS
            ? ExternalCredentialScope.DOCUMENT_STATUS_READ : ExternalCredentialScope.DOCUMENT_WRITE;
        SecurityBinding binding = captureSecurityBinding(principal, requiredScope);
        return issueVoucherReadTarget(aggregate, version, purpose, binding);
    }

    VoucherReadTarget internalVoucherReadTarget(ExternalDocumentAggregate aggregate,
        ExternalDocumentVersion version, VoucherReadPurpose purpose) {
        if (purpose != VoucherReadPurpose.INTERNAL_VIEW && purpose != VoucherReadPurpose.INTERNAL_RESTORE) {
            throw new TenantLifecycleFenceException("内部凭证读取用途无效");
        }
        if (aggregate == null || version == null || aggregate.id() <= 0
            || version.documentId() != aggregate.id() || version.sourceVersion() != aggregate.currentVersion()) {
            throw new TenantLifecycleFenceException("凭证读取目标与当前外部单据不一致");
        }
        Authentication authentication = currentAuthentication();
        if (!(authentication.getPrincipal() instanceof JwtUserPrincipal principal)
            || !aggregate.tenantCode().equals(principal.tenantCode())) throw actionFence();
        SecurityBinding binding = new SecurityBinding(
            SecurityContextHolder.getContext(), authentication, principal, Thread.currentThread()
        );
        return issueVoucherReadTarget(aggregate, version, purpose, binding);
    }

    private VoucherWriteTarget externalVoucherWriteTarget(ExternalDocumentAggregate aggregate,
        ExternalDocumentVersion version, ExternalApiPrincipal principal, ExternalDocumentRequest request,
        Long expectedVoucherId, long commandEventId) {
        if (aggregate == null || request == null || principal == null || aggregate.id() <= 0
            || !aggregate.tenantCode().equals(principal.tenantCode())
            || !aggregate.sourceCode().equals(principal.source())
            || (version != null && (version.documentId() != aggregate.id()
                || version.sourceVersion() != aggregate.currentVersion()))) throw actionFence();
        SecurityBinding binding = captureSecurityBinding(principal, ExternalCredentialScope.DOCUMENT_WRITE);
        VoucherReadTarget readTarget = expectedVoucherId == null ? null
            : currentVoucherReadTarget(aggregate, version, VoucherReadPurpose.EXTERNAL_WRITE, principal);
        if (readTarget != null && readTarget.voucherId() != expectedVoucherId) throw actionFence();
        return issueVoucherWriteTarget(aggregate, version, request, expectedVoucherId,
            VoucherWritePurpose.EXTERNAL_WRITE, principal.source(), null, commandEventId, binding, readTarget);
    }

    private VoucherWriteTarget writeTarget(ExternalDocumentAggregate aggregate,
        ExternalDocumentVersion version, CommandContext context, ExternalDocumentRequest request,
        Long expectedVoucherId, long commandEventId) {
        if (commandEventId <= 0) throw actionFence();
        if (context.internalActor() != null) {
            return internalVoucherWriteTarget(aggregate, version, request, context.internalActor(),
                context.recoverySource().sourceCode(), context.recoverySource().eventId(), commandEventId);
        }
        if (legacyFixtureRead(context.principal())) return null;
        return externalVoucherWriteTarget(aggregate, version, context.principal(), request, expectedVoucherId, commandEventId);
    }

    private VoucherSnapshot readVoucherForCommand(ExternalDocumentAggregate aggregate,
        ExternalDocumentVersion version, CommandContext context, ExternalDocumentAccountingActions accounting) {
        if (context.internalActor() != null) {
            return accounting.detail(internalVoucherReadTarget(aggregate, version, VoucherReadPurpose.INTERNAL_RESTORE));
        }
        return readExternalVoucher(aggregate, version, VoucherReadPurpose.EXTERNAL_WRITE,
            context.principal(), accounting);
    }

    private VoucherWriteTarget internalVoucherWriteTarget(ExternalDocumentAggregate aggregate,
        ExternalDocumentVersion version, ExternalDocumentRequest request) {
        Authentication authentication = currentAuthentication();
        if (!(authentication.getPrincipal() instanceof JwtUserPrincipal operator)) throw actionFence();
        Long sourceEventId = version == null ? null : version.requestEventId();
        return internalVoucherWriteTarget(aggregate, version, request, operator, aggregate.sourceCode(), sourceEventId, null);
    }

    private VoucherWriteTarget internalVoucherWriteTarget(ExternalDocumentAggregate aggregate,
        ExternalDocumentVersion version, ExternalDocumentRequest request, JwtUserPrincipal operator,
        String sourceCode, Long sourceEventId, Long commandEventId) {
        if (aggregate == null || request == null || operator == null || aggregate.id() <= 0
            || blank(sourceCode) || !java.util.Objects.equals(aggregate.sourceCode(), sourceCode)
            || sourceEventId == null || sourceEventId <= 0
            || (version == null ? aggregate.currentVoucherId() != null
                : version.documentId() != aggregate.id() || version.sourceVersion() != aggregate.currentVersion())) {
            throw actionFence();
        }
        Authentication authentication = currentAuthentication();
        if (authentication.getPrincipal() != operator || !aggregate.tenantCode().equals(operator.tenantCode())) {
            throw actionFence();
        }
        SecurityBinding binding = new SecurityBinding(
            SecurityContextHolder.getContext(), authentication, operator, Thread.currentThread()
        );
        VoucherReadTarget readTarget = aggregate.currentVoucherId() == null ? null
            : internalVoucherReadTarget(aggregate, version, VoucherReadPurpose.INTERNAL_RESTORE);
        return issueVoucherWriteTarget(aggregate, version, request, aggregate.currentVoucherId(),
            VoucherWritePurpose.INTERNAL_RESTORE, sourceCode, sourceEventId, commandEventId, binding, readTarget);
    }

    private VoucherWriteTarget issueVoucherWriteTarget(ExternalDocumentAggregate aggregate,
        ExternalDocumentVersion version, ExternalDocumentRequest request, Long expectedVoucherId,
        VoucherWritePurpose purpose, String sourceCode, Long sourceEventId, Long commandEventId,
        SecurityBinding binding, VoucherReadTarget readTarget) {
        binding.requireCurrent();
        if (aggregate.currentVoucherId() == null ? expectedVoucherId != null
            : !aggregate.currentVoucherId().equals(expectedVoucherId)) throw actionFence();
        Runnable currentValidator = () -> {
            binding.requireCurrent();
            ExternalDocumentAggregate currentAggregate = documents.findById(aggregate.id())
                .orElseThrow(ExternalDocumentCommandService::actionFence);
            if (!sameVoucherOwner(aggregate, currentAggregate)
                || !java.util.Objects.equals(currentAggregate.currentVoucherId(), expectedVoucherId)) throw actionFence();
            if (version != null) {
                ExternalDocumentVersion currentVersion = versions.findById(version.id())
                    .orElseThrow(ExternalDocumentCommandService::actionFence);
                if (!version.equals(currentVersion) || currentVersion.documentId() != currentAggregate.id()
                    || currentVersion.sourceVersion() != currentAggregate.currentVersion()) throw actionFence();
            }
            if (readTarget != null) readTarget.requireCurrent();
            binding.requireCurrent();
        };
        return new VoucherWriteTarget(aggregate.tenantCode(), aggregate.id(), expectedVoucherId, purpose,
            sourceCode, sourceEventId, commandEventId, request.sourceNo().trim(), request.requestId().trim(),
            request.documentType() == null ? "" : request.documentType().trim(),
            currentValidator, binding::requireCurrent, binding.owner());
    }

    private VoucherReadTarget issueVoucherReadTarget(ExternalDocumentAggregate aggregate,
        ExternalDocumentVersion version, VoucherReadPurpose purpose, SecurityBinding binding) {
        binding.requireCurrent();
        Long voucherId = aggregate.currentVoucherId();
        if (voucherId == null || voucherId <= 0) throw new VoucherReadTargetMissingException();
        List<ExternalVoucherLinkRepository.ExternalVoucherLink> forwardLinks =
            voucherLinks.findByDocumentVersionId(version.id());
        if (forwardLinks == null) throw actionFence();
        List<ExternalVoucherLinkRepository.ExternalVoucherLink> matching = forwardLinks.stream()
            .filter(link -> link != null && link.voucherId() == voucherId && link.documentVersionId() == version.id())
            .toList();
        if (matching.isEmpty()) {
            if (voucherLinks.findByVoucherId(voucherId).isPresent()) throw actionFence();
            throw new VoucherReadTargetMissingException();
        }
        if (matching.size() != 1) throw actionFence();
        ExternalVoucherLinkRepository.ExternalVoucherLink link = matching.get(0);
        requireReverseLink(link);
        binding.requireCurrent();
        Runnable currentValidator = () -> {
            binding.requireCurrent();
            ExternalDocumentAggregate currentAggregate = documents.findById(aggregate.id())
                .orElseThrow(ExternalDocumentCommandService::actionFence);
            if (!sameVoucherOwner(aggregate, currentAggregate)
                || !java.util.Objects.equals(currentAggregate.currentVoucherId(), voucherId)) throw actionFence();
            ExternalDocumentVersion currentVersion = versions.findById(version.id())
                .orElseThrow(ExternalDocumentCommandService::actionFence);
            if (!version.equals(currentVersion) || currentVersion.documentId() != currentAggregate.id()
                || currentVersion.sourceVersion() != currentAggregate.currentVersion()) throw actionFence();
            List<ExternalVoucherLinkRepository.ExternalVoucherLink> currentLinks =
                voucherLinks.findByDocumentVersionId(currentVersion.id());
            if (currentLinks == null || currentLinks.stream().filter(link::equals).count() != 1) throw actionFence();
            requireReverseLink(link);
            binding.requireCurrent();
        };
        return new VoucherReadTarget(aggregate.tenantCode(), voucherId, purpose, currentValidator, binding.owner());
    }

    private void requireReverseLink(ExternalVoucherLinkRepository.ExternalVoucherLink expected) {
        ExternalVoucherLinkRepository.ExternalVoucherLink reverse = voucherLinks.findByVoucherId(expected.voucherId())
            .orElseThrow(ExternalDocumentCommandService::actionFence);
        if (!expected.equals(reverse)) throw actionFence();
    }

    private boolean sameVoucherOwner(ExternalDocumentAggregate expected, ExternalDocumentAggregate current) {
        return current.id() == expected.id() && current.tenantCode().equals(expected.tenantCode())
            && current.sourceCode().equals(expected.sourceCode()) && current.sourceNo().equals(expected.sourceNo())
            && current.currentVersion() == expected.currentVersion()
            && java.util.Objects.equals(current.currentVoucherId(), expected.currentVoucherId())
            && java.util.Objects.equals(current.managementMode(), expected.managementMode());
    }

    private SecurityBinding captureSecurityBinding(ExternalApiPrincipal principal, ExternalCredentialScope scope) {
        Authentication authentication = currentAuthentication();
        if (authentication.getPrincipal() != principal || principal.credentialId() <= 0
            || principal.scopes() == null || !principal.scopes().contains(scope)) throw actionFence();
        return new SecurityBinding(
            SecurityContextHolder.getContext(), authentication, principal, Thread.currentThread()
        );
    }

    private static Authentication currentAuthentication() {
        SecurityContext context = SecurityContextHolder.getContext();
        Authentication authentication = context == null ? null : context.getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) throw actionFence();
        return authentication;
    }

    private static boolean isCurrentExternalPrincipal(ExternalApiPrincipal principal) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.isAuthenticated() && authentication.getPrincipal() == principal;
    }

    private boolean legacyFixtureRead(ExternalApiPrincipal principal) {
        return lifecycleWriteGuard == null && !isCurrentExternalPrincipal(principal);
    }

    private VoucherSnapshot readExternalVoucher(ExternalDocumentAggregate aggregate, ExternalApiPrincipal principal,
        ExternalDocumentAccountingActions accounting) {
        if (legacyFixtureRead(principal)) return accounting.detail(requireVoucher(aggregate));
        ExternalDocumentVersion version = versions.find(aggregate.id(), aggregate.currentVersion())
            .orElseThrow(() -> new BusinessException(4875, "外部单据当前版本不存在", HttpStatus.CONFLICT));
        return readExternalVoucher(aggregate, version, VoucherReadPurpose.EXTERNAL_WRITE, principal, accounting);
    }

    private VoucherSnapshot readExternalVoucher(ExternalDocumentAggregate aggregate, ExternalDocumentVersion version,
        VoucherReadPurpose purpose, ExternalApiPrincipal principal, ExternalDocumentAccountingActions accounting) {
        if (legacyFixtureRead(principal)) return accounting.detail(requireVoucher(aggregate));
        return accounting.detail(currentVoucherReadTarget(aggregate, version, purpose, principal));
    }

    private static TenantLifecycleFenceException actionFence() {
        return new TenantLifecycleFenceException("凭证读取目标的当前身份或关联已失效");
    }

    private record SecurityBinding(SecurityContext context, Authentication authentication,
        Object principal, Thread owner) {
        private void requireCurrent() {
            if (context == null || authentication == null || principal == null || owner == null
                || Thread.currentThread() != owner || SecurityContextHolder.getContext() != context
                || context.getAuthentication() != authentication || !authentication.isAuthenticated()
                || authentication.getPrincipal() != principal) throw actionFence();
        }
    }

    private boolean isPosted(VoucherSnapshot voucher) {
        return "已记账".equals(voucher.status());
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("外部单据 JSON 序列化失败", exception);
        }
    }

    String normalizedBusinessPayload(ExternalDocumentRequest request) {
        java.util.Map<String, Object> value = new LinkedHashMap<>();
        value.put("source", request.source());
        value.put("source_no", request.sourceNo());
        value.put("action", request.action());
        value.put("doc_type", request.documentType());
        value.put("biz_date", request.bizDate());
        value.put("amount", request.amount());
        value.put("tax_amount", request.taxAmount());
        value.put("summary", request.summary());
        value.put("source_version", request.sourceVersion());
        value.put("details", request.details());
        value.put("dimensions", request.dimensions());
        value.put("schema_version", request.schemaVersion());
        value.put("currency", request.currency());
        value.put("attachment_ids", request.attachmentIds());
        value.put("cancel_reason", request.cancelReason());
        value.put("custom_fields", request.customFields());
        return writeJson(value);
    }

    private byte[] writeBytes(Object value) {
        try {
            return objectMapper.writeValueAsBytes(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("外部单据 JSON 序列化失败", exception);
        }
    }

    private ExternalDocumentResponse readResponse(String value) {
        try {
            return objectMapper.readValue(value, ExternalDocumentResponse.class);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("外部单据历史响应无法读取", exception);
        }
    }

    boolean jsonEquivalent(String left, String right) {
        try {
            return jsonEquivalent(objectMapper.readTree(left), objectMapper.readTree(right));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("外部单据历史载荷无法读取", exception);
        }
    }

    private boolean jsonEquivalent(
        com.fasterxml.jackson.databind.JsonNode left,
        com.fasterxml.jackson.databind.JsonNode right
    ) {
        if (left == null || right == null) return left == right;
        if (left.isNumber() && right.isNumber()) {
            return left.decimalValue().compareTo(right.decimalValue()) == 0;
        }
        if (left.isArray() && right.isArray()) {
            if (left.size() != right.size()) return false;
            for (int index = 0; index < left.size(); index++) {
                if (!jsonEquivalent(left.get(index), right.get(index))) return false;
            }
            return true;
        }
        if (left.isObject() && right.isObject()) {
            if (left.size() != right.size()) return false;
            java.util.Iterator<String> names = left.fieldNames();
            while (names.hasNext()) {
                String name = names.next();
                if (!right.has(name) || !jsonEquivalent(left.get(name), right.get(name))) return false;
            }
            return true;
        }
        return left.equals(right);
    }

    private String sha256(byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }

    private String quote(String value) {
        return writeJson(value);
    }

    private void require(boolean condition, int code, String message, HttpStatus status) {
        if (!condition) throw new BusinessException(code, message, status);
    }

    private boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private record CommandContext(
        ExternalDocumentRequest request,
        ExternalApiPrincipal principal,
        String tenantCode,
        String sourceCode,
        JwtUserPrincipal internalActor,
        InternalRecoverySource recoverySource,
        byte[] rawBody,
        String bodySha256,
        String normalizedPayload,
        String action
    ) {
        private CommandContext {
            rawBody = rawBody.clone();
        }

        @Override
        public byte[] rawBody() {
            return rawBody.clone();
        }
    }

    record RestoreSource(
        ExternalDocumentAggregate aggregate,
        long documentVersionId,
        ExternalDocumentRequest request,
        String ruleSnapshot,
        String mappingSnapshot,
        VoucherReadTarget voucherReadTarget,
        VoucherWriteTarget voucherWriteTarget
    ) {
    }
}
