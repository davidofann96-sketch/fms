package com.fms.external;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.common.exception.BusinessException;
import com.fms.external.ExternalRequestEventRepository.ExternalRequestAttempt;
import com.fms.external.ExternalRequestEventRepository.ExternalRequestEvent;
import com.fms.auxiliary.AuxiliaryService;
import com.fms.external.ExternalDocumentCommandService.AuxiliaryLookupTarget;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleWriteGuard;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 在命令事务回滚后保存拒绝事实；映射建议、关键审计与通知 outbox 共用一个独立事务。 */
@Service
class ExternalFailureEventRecorder {
    static final String TECHNICAL_FAILURE_CODE = "5900";
    static final int TECHNICAL_FAILURE_BUSINESS_CODE = 5900;
    private static final Set<HttpStatus> RECORDABLE_BUSINESS_STATUSES = Set.of(
        HttpStatus.BAD_REQUEST,
        HttpStatus.CONFLICT,
        HttpStatus.UNPROCESSABLE_ENTITY
    );
    private final ExternalRequestEventRepository events;
    private final ExternalSecretProtector protector;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate requiresNew;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final ExternalCodeMappingRepository codeMappings;
    private final ExternalOutboxRepository outboxRepository;
    private final ExternalOutboxDispatcher outboxDispatcher;
    private final AuxiliaryService auxiliaryService;

    ExternalFailureEventRecorder(
        ExternalRequestEventRepository events,
        ExternalSecretProtector protector,
        ObjectMapper objectMapper,
        PlatformTransactionManager transactionManager
    ) {
        this(events, protector, objectMapper, transactionManager, null, null, null, null, null);
    }

    ExternalFailureEventRecorder(
        ExternalRequestEventRepository events,
        ExternalSecretProtector protector,
        ObjectMapper objectMapper,
        PlatformTransactionManager transactionManager,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this(events, protector, objectMapper, transactionManager, lifecycleWriteGuard, null, null, null, null);
    }

    ExternalFailureEventRecorder(
        ExternalRequestEventRepository events,
        ExternalSecretProtector protector,
        ObjectMapper objectMapper,
        PlatformTransactionManager transactionManager,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        ExternalCodeMappingRepository codeMappings,
        ExternalOutboxRepository outboxRepository,
        ExternalOutboxDispatcher outboxDispatcher
    ) {
        this(events, protector, objectMapper, transactionManager, lifecycleWriteGuard, codeMappings,
            outboxRepository, outboxDispatcher, null);
    }

    @Autowired
    ExternalFailureEventRecorder(
        ExternalRequestEventRepository events,
        ExternalSecretProtector protector,
        ObjectMapper objectMapper,
        PlatformTransactionManager transactionManager,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        ExternalCodeMappingRepository codeMappings,
        ExternalOutboxRepository outboxRepository,
        ExternalOutboxDispatcher outboxDispatcher,
        AuxiliaryService auxiliaryService
    ) {
        this.events = events;
        this.protector = protector;
        this.objectMapper = objectMapper;
        this.requiresNew = new TransactionTemplate(transactionManager);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.requiresNew.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.codeMappings = codeMappings;
        this.outboxRepository = outboxRepository;
        this.outboxDispatcher = outboxDispatcher;
        this.auxiliaryService = auxiliaryService;
    }

    void recordIfIdentifiableBusinessRejection(
        ExternalDocumentRequest request,
        ExternalApiPrincipal principal,
        byte[] rawBody,
        BusinessException failure
    ) {
        recordIfIdentifiableBusinessRejection(request, principal, rawBody, failure, null);
    }

    void recordIfIdentifiableBusinessRejection(
        ExternalDocumentRequest request,
        ExternalApiPrincipal principal,
        byte[] rawBody,
        BusinessException failure,
        AuxiliaryLookupTarget auxiliaryLookupTarget
    ) {
        if (principal == null) return;
        recordBusinessRejection(request, new RequestOrigin(principal.tenantCode(), principal.source()), rawBody,
            failure, auxiliaryLookupTarget);
    }

    void recordInternalBusinessRejection(ExternalDocumentRequest request,
        ExternalDocumentCommandService.InternalRecoverySource source, byte[] rawBody,
        BusinessException failure) {
        recordInternalBusinessRejection(request, source, rawBody, failure, null);
    }

    void recordInternalBusinessRejection(ExternalDocumentRequest request,
        ExternalDocumentCommandService.InternalRecoverySource source, byte[] rawBody,
        BusinessException failure, AuxiliaryLookupTarget auxiliaryLookupTarget) {
        if (source == null) return;
        source.requireCurrentOperator();
        source.validateRequest(request);
        recordBusinessRejection(request, new RequestOrigin(source.tenantCode(), source.sourceCode()), rawBody,
            failure, auxiliaryLookupTarget);
    }

    private void recordBusinessRejection(ExternalDocumentRequest request, RequestOrigin origin,
        byte[] rawBody, BusinessException failure, AuxiliaryLookupTarget auxiliaryLookupTarget) {
        if (failure == null || !RECORDABLE_BUSINESS_STATUSES.contains(failure.status())
            || !identifiable(request, origin)) {
            return;
        }
        ExternalCodeMappingSuggestionRejection suggestionRejection =
            failure instanceof ExternalCodeMappingSuggestionRejection rejected ? rejected : null;
        ExternalCodeMappingSuggestionRejection.Candidate suggestion =
            suggestionRejection == null ? null : suggestionRejection.candidate();
        if (suggestion != null && (lifecycleWriteGuard == null || codeMappings == null
            || outboxRepository == null || outboxDispatcher == null
            || auxiliaryService == null || auxiliaryLookupTarget == null
            || !origin.tenantCode().equals(auxiliaryLookupTarget.tenantCode())
            || suggestion.targetValueId() != auxiliaryLookupTarget.targetValueId()
            || !suggestion.dimensionType().equals(auxiliaryLookupTarget.dimensionType())
            || !suggestion.targetValueCode().equals(auxiliaryLookupTarget.targetValueCode()))) {
            throw new IllegalStateException("外部编码映射建议原子记录链未初始化");
        }
        if (suggestion != null) {
            auxiliaryLookupTarget.requireSource(origin.tenantCode(), origin.sourceCode(),
                request.sourceNo().trim(), request.requestId().trim());
        }
        String requestId = request.requestId().trim();
        byte[] exactBody = null;
        byte[] encrypted = null;
        try {
            exactBody = rawBody == null || rawBody.length == 0 ? writeBody(request) : rawBody.clone();
            String bodySha256 = sha256(exactBody);
            encrypted = protector.protect(exactBody);
            byte[] protectedBody = encrypted;
            String safeSummary = writeBusinessSummary(request, failure);
            String[] committedOutboxEventKey = new String[1];
            requiresNew.executeWithoutResult(status -> {
                requireEnabledTenant(origin.tenantCode());
                var claim = events.claimAttempt(new ExternalRequestAttempt(
                    requestId,
                    origin.tenantCode(),
                    origin.sourceCode(),
                    request.sourceNo().trim(),
                    request.sourceVersion(),
                    request.action().trim().toUpperCase(Locale.ROOT),
                    bodySha256,
                    protectedBody
                ));
                if (!claim.claimed()) return;
                events.saveResponse(
                    claim.event().id(), ExternalRequestOutcome.BUSINESS_REJECTED.name(), safeSummary,
                    Integer.toString(failure.code())
                );
                if (suggestion != null) {
                    saveRejectedSuggestion(origin, requestId, request.sourceNo().trim(), suggestion, auxiliaryLookupTarget,
                        committedOutboxEventKey);
                }
            });
            if (committedOutboxEventKey[0] != null) {
                outboxDispatcher.dispatchByEventKey(committedOutboxEventKey[0]);
            }
        } finally {
            if (exactBody != null) Arrays.fill(exactBody, (byte) 0);
            if (encrypted != null) Arrays.fill(encrypted, (byte) 0);
        }
    }

    private void saveRejectedSuggestion(
        RequestOrigin origin,
        String requestId,
        String sourceNo,
        ExternalCodeMappingSuggestionRejection.Candidate candidate,
        AuxiliaryLookupTarget auxiliaryLookupTarget,
        String[] committedOutboxEventKey
    ) {
        if (auxiliaryLookupTarget == null || auxiliaryService == null) {
            throw new TenantLifecycleFenceException("外部映射建议真实辅助目标复核依赖缺失");
        }
        auxiliaryLookupTarget.requireSource(origin.tenantCode(), origin.sourceCode(), sourceNo, requestId);
        if (!origin.tenantCode().equals(auxiliaryLookupTarget.tenantCode())
            || candidate.targetValueId() != auxiliaryLookupTarget.targetValueId()
            || !candidate.dimensionType().equals(auxiliaryLookupTarget.dimensionType())
            || !candidate.targetValueCode().equals(auxiliaryLookupTarget.targetValueCode())) {
            throw new TenantLifecycleFenceException("外部映射建议辅助目标与当前拒绝来源不一致");
        }
        auxiliaryService.requireCurrentExternalSuggestionTarget(auxiliaryLookupTarget);
        auxiliaryLookupTarget.requireCurrent();
        LocalDateTime now = LocalDateTime.now();
        ExternalCodeMapping mapping = codeMappings.save(ExternalCodeMapping.pendingSuggestion(
            codeMappings.nextId(), origin.tenantCode(), origin.sourceCode(), candidate.dimensionType(),
            candidate.externalCode(), candidate.externalName(), candidate.targetValueId(),
            candidate.matchMethod(), candidate.suggestionReason(), now
        ));
        String eventKey = rejectedSuggestionEventKey(requestId);
        outboxRepository.enqueue(
            origin.tenantCode(), eventKey, ExternalOutboxDispatcher.REJECTED_MAPPING_NOTICE_EVENT_TYPE,
            writeRejectedSuggestionNotice(requestId, mapping, candidate)
        );
        committedOutboxEventKey[0] = eventKey;
    }

    private String writeRejectedSuggestionNotice(
        String requestId,
        ExternalCodeMapping mapping,
        ExternalCodeMappingSuggestionRejection.Candidate candidate
    ) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("requestId", requestId);
        payload.put("mappingId", mapping.mappingId());
        payload.put("dimensionType", candidate.dimensionType());
        payload.put("externalCode", candidate.externalCode());
        payload.put("title", "外部编码需要处理");
        payload.put("content", candidate.notificationContent());
        payload.put("targetPath", "/external-code-mappings");
        payload.put("auditAction", "生成外部编码映射建议");
        payload.put("auditTargetType", "外部系统接入");
        payload.put("auditTargetCode", mapping.source() + ":" + candidate.dimensionType() + ":" + candidate.externalCode());
        payload.put("auditAfter", "目标=" + candidate.targetValueCode() + ";原因=" + candidate.suggestionReason());
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("外部编码映射建议通知无法序列化", exception);
        }
    }

    private String rejectedSuggestionEventKey(String requestId) {
        return "external:rejected-mapping:" + sha256(requestId.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 保存已鉴权请求的内部技术失败。该方法只在调用方业务事务已经回滚后使用，
     * 并通过独立事务保留可安全查询、可用相同正文重试的请求事件。
     */
    void recordTechnicalFailure(
        ExternalDocumentRequest request,
        ExternalApiPrincipal principal,
        byte[] rawBody,
        Throwable failure
    ) {
        if (principal == null) return;
        recordTechnicalFailure(request, new RequestOrigin(principal.tenantCode(), principal.source()), rawBody, failure);
    }

    void recordInternalTechnicalFailure(ExternalDocumentRequest request,
        ExternalDocumentCommandService.InternalRecoverySource source, byte[] rawBody, Throwable failure) {
        if (source == null) return;
        source.requireCurrentOperator();
        source.validateRequest(request);
        recordTechnicalFailure(request, new RequestOrigin(source.tenantCode(), source.sourceCode()), rawBody, failure);
    }

    private void recordTechnicalFailure(ExternalDocumentRequest request, RequestOrigin origin,
        byte[] rawBody, Throwable failure) {
        if (!identifiable(request, origin)) return;
        String requestId = request.requestId().trim();
        byte[] exactBody = null;
        byte[] encrypted = null;
        try {
            exactBody = rawBody == null || rawBody.length == 0 ? writeBody(request) : rawBody.clone();
            String bodySha256 = sha256(exactBody);
            encrypted = protector.protect(exactBody);
            byte[] protectedBody = encrypted;
            String safeSummary = writeTechnicalSummary(request);
            try {
                requiresNew.executeWithoutResult(status -> {
                    requireEnabledTenant(origin.tenantCode());
                    ExternalRequestEvent existing = events.findByRequestId(requestId).orElse(null);
                    if (existing != null) {
                        if (!sameIdentity(existing, request, origin)) return;
                        // 正文冲突由命令幂等校验返回 409；记录器不能覆盖另一请求的事实。
                        if (!java.util.Objects.equals(bodySha256, existing.bodySha256())) return;
                        // 业务拒绝是原始事实，不允许被技术失败覆盖；已接受也不能降级。
                        if (ExternalRequestOutcome.BUSINESS_REJECTED.name().equals(existing.outcome())
                            || ExternalRequestOutcome.ACCEPTED.name().equals(existing.outcome())) {
                            return;
                        }
                        events.saveResponse(
                            existing.id(), ExternalRequestOutcome.TECHNICAL_FAILED.name(), safeSummary,
                            TECHNICAL_FAILURE_CODE
                        );
                        return;
                    }
                    ExternalRequestEvent event = events.insertAttempt(new ExternalRequestAttempt(
                        requestId,
                        origin.tenantCode(),
                        origin.sourceCode(),
                        request.sourceNo().trim(),
                        request.sourceVersion(),
                        request.action().trim().toUpperCase(Locale.ROOT),
                        bodySha256,
                        protectedBody
                    ));
                    events.saveResponse(
                        event.id(), ExternalRequestOutcome.TECHNICAL_FAILED.name(), safeSummary,
                        TECHNICAL_FAILURE_CODE
                    );
                });
            } catch (RuntimeException lifecycleRejection) {
                if (!isLifecycleRejection(lifecycleRejection)) throw lifecycleRejection;
            }
        } finally {
            if (exactBody != null) Arrays.fill(exactBody, (byte) 0);
            if (encrypted != null) Arrays.fill(encrypted, (byte) 0);
        }
    }

    private byte[] writeBody(ExternalDocumentRequest request) {
        try {
            return objectMapper.writeValueAsBytes(request);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("外部拒绝事件正文无法序列化", exception);
        }
    }

    private String writeBusinessSummary(ExternalDocumentRequest request, BusinessException failure) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("document_type", request.documentType());
        summary.put("business_date", request.bizDate());
        summary.put("amount", request.amount());
        summary.put("tax_amount", request.taxAmount());
        summary.put("currency", request.currency());
        summary.put("summary", limited(request.summary(), 200));
        summary.put("status", ExternalRequestOutcome.BUSINESS_REJECTED.name());
        summary.put("error_code", Integer.toString(failure.code()));
        summary.put("request_id", request.requestId().trim());
        summary.put("source_no", request.sourceNo().trim());
        summary.put("source_version", request.sourceVersion());
        summary.put("action", request.action().trim().toUpperCase(Locale.ROOT));
        summary.put("message", limited(failure.getMessage(), 200));
        try {
            return objectMapper.writeValueAsString(summary);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("外部拒绝事件业务摘要无法序列化", exception);
        }
    }

    private String writeTechnicalSummary(ExternalDocumentRequest request) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("document_type", request.documentType());
        summary.put("business_date", request.bizDate());
        summary.put("amount", request.amount());
        summary.put("tax_amount", request.taxAmount());
        summary.put("currency", request.currency());
        summary.put("summary", limited(request.summary(), 200));
        summary.put("status", ExternalRequestOutcome.TECHNICAL_FAILED.name());
        summary.put("error_code", TECHNICAL_FAILURE_CODE);
        summary.put("request_id", request.requestId().trim());
        summary.put("source_no", request.sourceNo().trim());
        summary.put("source_version", request.sourceVersion());
        summary.put("action", request.action().trim().toUpperCase(Locale.ROOT));
        summary.put("message", "外部接口临时不可用");
        try {
            return objectMapper.writeValueAsString(summary);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("外部技术失败摘要无法序列化", exception);
        }
    }

    private boolean sameIdentity(
        ExternalRequestEvent existing,
        ExternalDocumentRequest request,
        ExternalApiPrincipal principal
    ) {
        return principal != null && sameIdentity(existing, request,
            new RequestOrigin(principal.tenantCode(), principal.source()));
    }

    private boolean sameIdentity(ExternalRequestEvent existing, ExternalDocumentRequest request,
        RequestOrigin origin) {
        return java.util.Objects.equals(existing.tenantCode(), origin.tenantCode())
            && java.util.Objects.equals(existing.sourceCode(), origin.sourceCode())
            && java.util.Objects.equals(existing.sourceNo(), request.sourceNo().trim())
            && existing.sourceVersion() == request.sourceVersion()
            && java.util.Objects.equals(
                existing.action(), request.action().trim().toUpperCase(Locale.ROOT)
            );
    }

    private boolean identifiable(ExternalDocumentRequest request, ExternalApiPrincipal principal) {
        return request != null && principal != null
            && identifiable(request, new RequestOrigin(principal.tenantCode(), principal.source()));
    }

    private boolean identifiable(ExternalDocumentRequest request, RequestOrigin origin) {
        return request != null && origin != null
            && !blank(request.requestId())
            && !blank(request.sourceNo())
            && request.sourceVersion() != null
            && request.sourceVersion() > 0
            && !blank(request.action())
            && !blank(origin.tenantCode())
            && !blank(origin.sourceCode());
    }

    private record RequestOrigin(String tenantCode, String sourceCode) { }

    private String limited(String value, int maxLength) {
        if (value == null) return null;
        String normalized = value.trim();
        return normalized.length() <= maxLength ? normalized : normalized.substring(0, maxLength);
    }

    private String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }

    private boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private void requireEnabledTenant(String tenantCode) {
        if (lifecycleWriteGuard != null) {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }

    private boolean isLifecycleRejection(RuntimeException exception) {
        return exception instanceof TenantLifecycleFenceException
            || exception instanceof BusinessException businessException && businessException.code() == 2006;
    }
}
