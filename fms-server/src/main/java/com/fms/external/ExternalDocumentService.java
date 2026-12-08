package com.fms.external;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.AuditService;
import com.fms.auth.AuthUserRepository;
import com.fms.auxiliary.AuxiliaryRepository;
import com.fms.auxiliary.AuxiliaryService;
import com.fms.auxiliary.AuxiliaryValueRecord;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.ExternalVoucherWriteScope;
import com.fms.employee.EmployeeRecord;
import com.fms.employee.EmployeeService;
import com.fms.notice.NoticeService;
import com.fms.tenant.TenantTableRouteService.NoticePublishIntent;
import com.fms.notice.NoticeType;
import com.fms.period.AccountingPeriodService;
import com.fms.voucher.VoucherCreateRequest;
import com.fms.voucher.VoucherEntryAuxiliaryRequest;
import com.fms.voucher.VoucherEntryRequest;
import com.fms.voucher.VoucherResponse;
import com.fms.voucher.VoucherService;
import com.fms.external.ExternalDocumentAccountingActions.VoucherSnapshot;
import com.fms.external.ExternalDocumentCommandService.AuxiliaryLookupTarget;
import com.fms.security.JwtUserPrincipal;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class ExternalDocumentService {
    private final ExternalMappingRuleService mappingRules;
    private final ExternalSubjectGuard subjectGuard;
    private final VoucherService voucherService;
    private final ExternalDocumentRepository repository;
    private final AuditService auditService;
    private final NoticeService noticeService;
    private final AuthUserRepository users;
    private final AccountingPeriodService periodService;
    private final ExternalCodeMappingRepository codeMappingRepository;
    private final ExternalUnknownCodePolicyService unknownCodePolicies;
    private final AuxiliaryRepository fixtureAuxiliaryRepository;
    private final AuxiliaryService auxiliaryService;
    private final EmployeeService employeeService;
    private final ExternalDocumentCommandService commandService;
    private final TenantTableRouteService tenantTableRouteService;
    private final ExternalFailureEventRecorder failureEventRecorder;
    private final ExternalRuleRuntimeService ruleRuntime;
    private final TransactionTemplate rejectedSuggestionTransaction;
    private ObjectMapper objectMapper;

    @Autowired
    ExternalDocumentService(ExternalMappingRuleService mappingRules, ExternalSubjectGuard subjectGuard, VoucherService voucherService,
                            ExternalDocumentRepository repository, AuditService auditService, NoticeService noticeService, AuthUserRepository users,
                             AccountingPeriodService periodService, ExternalCodeMappingRepository codeMappingRepository,
                             ExternalUnknownCodePolicyService unknownCodePolicies, AuxiliaryService auxiliaryService,
                             EmployeeService employeeService, ExternalDocumentCommandService commandService,
                             ExternalFailureEventRecorder failureEventRecorder,
                             ExternalRuleRuntimeService ruleRuntime,
                             PlatformTransactionManager transactionManager,
                             TenantTableRouteService tenantTableRouteService) {
        this.mappingRules = mappingRules;
        this.subjectGuard = subjectGuard;
        this.voucherService = voucherService;
        this.repository = repository;
        this.auditService = auditService;
        this.noticeService = noticeService;
        this.users = users;
        this.periodService = periodService;
        this.codeMappingRepository = codeMappingRepository;
        this.unknownCodePolicies = unknownCodePolicies;
        this.fixtureAuxiliaryRepository = null;
        this.auxiliaryService = auxiliaryService;
        this.employeeService = employeeService;
        this.commandService = commandService;
        this.tenantTableRouteService = tenantTableRouteService;
        this.failureEventRecorder = failureEventRecorder;
        this.ruleRuntime = ruleRuntime;
        this.rejectedSuggestionTransaction = transactionManager == null ? null : newRequiresNewTransaction(transactionManager);
    }

    /** 保留非 Spring 测试构造兼容；生产 Bean 必须走带事务管理器的构造器。 */
    ExternalDocumentService(ExternalMappingRuleService mappingRules, ExternalSubjectGuard subjectGuard, VoucherService voucherService,
                            ExternalDocumentRepository repository, AuditService auditService, NoticeService noticeService, AuthUserRepository users,
                            AccountingPeriodService periodService, ExternalCodeMappingRepository codeMappingRepository,
                            ExternalUnknownCodePolicyService unknownCodePolicies, AuxiliaryRepository auxiliaryRepository,
                            EmployeeService employeeService, ExternalDocumentCommandService commandService,
                            ExternalFailureEventRecorder failureEventRecorder,
                            ExternalRuleRuntimeService ruleRuntime) {
        this.mappingRules = mappingRules;
        this.subjectGuard = subjectGuard;
        this.voucherService = voucherService;
        this.repository = repository;
        this.auditService = auditService;
        this.noticeService = noticeService;
        this.users = users;
        this.periodService = periodService;
        this.codeMappingRepository = codeMappingRepository;
        this.unknownCodePolicies = unknownCodePolicies;
        this.fixtureAuxiliaryRepository = auxiliaryRepository;
        this.auxiliaryService = null;
        this.employeeService = employeeService;
        this.commandService = commandService;
        this.tenantTableRouteService = null;
        this.failureEventRecorder = failureEventRecorder;
        this.ruleRuntime = ruleRuntime;
        this.rejectedSuggestionTransaction = null;
    }

    @Autowired
    void setObjectMapper(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    void restoreExternalManagementFromSnapshot(long documentId, String tenantCode, String operatorName) {
        if (commandService == null || objectMapper == null) {
            throw new BusinessException(4876, "外部单据恢复链未初始化", HttpStatus.CONFLICT);
        }
        ExternalDocumentCommandService.RestoreSource source =
            commandService.prepareRestoreSource(documentId, tenantCode);
        VoucherCreateRequest prepared = restoreVoucherRequest(source, tenantCode);
        String preparer = operatorName == null || operatorName.isBlank() ? "异常中心恢复" : operatorName.trim();
        ExternalDocumentAccountingActions accounting = new ExternalDocumentAccountingActions() {
            @Override
            public boolean referenceOnly() {
                return prepared == null;
            }

            @Override
            public VoucherSnapshot createPending() {
                throw new TenantLifecycleFenceException("恢复凭证写入缺少已签发目标");
            }

            @Override
            public VoucherSnapshot createPending(ExternalDocumentCommandService.VoucherWriteTarget target) {
                return snapshot(voucherService.createFromExternal(
                    restoreVoucherRequestForWrite(source, prepared, target), preparer, target
                ));
            }

            @Override
            public VoucherSnapshot detail(long voucherId) {
                return snapshot(detailForLegacyFixture(voucherId, tenantCode));
            }

            @Override
            public VoucherSnapshot detail(ExternalDocumentCommandService.VoucherReadTarget target) {
                return snapshot(voucherService.detailForExternal(target));
            }

            @Override
            public VoucherSnapshot update(long voucherId) {
                throw new TenantLifecycleFenceException("恢复凭证更新缺少已签发目标");
            }

            @Override
            public VoucherSnapshot update(ExternalDocumentCommandService.VoucherWriteTarget target) {
                return snapshot(voucherService.updateFromExternal(
                    target, restoreVoucherRequestForWrite(source, prepared, target)
                ));
            }

            @Override
            public VoucherSnapshot voidVoucher(long voucherId) {
                return snapshot(voucherService.voidFromExternal(voucherId, tenantCode));
            }

            @Override
            public VoucherSnapshot voidVoucher(ExternalDocumentCommandService.VoucherWriteTarget target) {
                return snapshot(voucherService.voidFromExternal(target));
            }

            @Override
            public VoucherSnapshot createReversal(long voucherId) {
                return snapshot(voucherService.redReversalFromExternal(voucherId, tenantCode, preparer));
            }

            @Override
            public VoucherSnapshot createReversal(ExternalDocumentCommandService.VoucherWriteTarget target) {
                return snapshot(voucherService.redReversalFromExternal(target, preparer));
            }

            @Override
            public VoucherSnapshot createReplacement() {
                throw new TenantLifecycleFenceException("恢复替代凭证创建缺少已签发目标");
            }

            @Override
            public VoucherSnapshot createReplacement(ExternalDocumentCommandService.VoucherWriteTarget target) {
                return snapshot(voucherService.createDraftFromExternal(
                    restoreVoucherRequestForWrite(source, prepared, target), preparer, target
                ));
            }

            private VoucherSnapshot snapshot(VoucherResponse value) {
                return new VoucherSnapshot(
                    value.voucherId(), existingReceiptNumber(value), value.formalNo(), value.status(), value.year(), value.month()
                );
            }
        };
        commandService.restoreExternalManagement(source, accounting);
    }

    private VoucherCreateRequest restoreVoucherRequest(
        ExternalDocumentCommandService.RestoreSource source,
        String tenantCode
    ) {
        ExternalDocumentRequest request = source.request();
        JsonNode rule = readSnapshot(source.ruleSnapshot(), "规则");
        if ("REFERENCE_ONLY".equals(rule.path("accountingImpact").asText())) return null;
        List<ExternalMappingEntry> ruleEntries = objectMapper.convertValue(
            rule.path("entries"), new TypeReference<List<ExternalMappingEntry>>() { }
        );
        if (ruleEntries == null || ruleEntries.isEmpty()) {
            throw new BusinessException(4876, "最新已受理快照缺少制证分录", HttpStatus.CONFLICT);
        }
        List<VoucherEntryAuxiliaryRequest> auxiliaries = restoreAuxiliaries(source.mappingSnapshot());
        VoucherResponse current = voucherService.detailForExternal(source.voucherReadTarget());
        List<VoucherEntryRequest> entries = new ArrayList<>();
        for (ExternalMappingEntry entry : ruleEntries) {
            List<ExternalCalculatedAmount> calculated = new ExternalMappingAmountCalculator().calculateLines(
                entry.amountSource(), entry.aggregation(), entry.groupBy(), request.details(), request.amount(),
                request.taxAmount(), entry.fixedAmount()
            );
            for (ExternalCalculatedAmount amount : calculated) {
                BigDecimal value = amount.amount();
                entries.add(new VoucherEntryRequest(
                    entry.subjectCode(), renderSummary(entry.summaryTemplate(), request),
                    "DEBIT".equals(entry.direction()) ? value : BigDecimal.ZERO,
                    "CREDIT".equals(entry.direction()) ? value : BigDecimal.ZERO,
                    auxiliaries, null, externalSourceLineNo(entry, amount.key()),
                    externalSourceAggregationKey(entry, amount.key()), entry.sequence(), amount.sourceLineNos()
                ));
            }
        }
        return new VoucherCreateRequest(
            tenantCode, request.bizDate().getYear(), request.bizDate().getMonthValue(), null,
            current.voucherType(), request.bizDate(), request.summary(), source.aggregate().sourceCode(),
            source.aggregate().sourceNo(), source.aggregate().currentVersion(), entries
        );
    }

    private VoucherCreateRequest restoreVoucherRequestForWrite(
        ExternalDocumentCommandService.RestoreSource source,
        VoucherCreateRequest request,
        ExternalDocumentCommandService.VoucherWriteTarget target
    ) {
        if (request == null || target == null || tenantTableRouteService == null) {
            throw new TenantLifecycleFenceException("恢复凭证校验缺少已签发写入目标");
        }
        JsonNode rule = readSnapshot(source.ruleSnapshot(), "规则");
        List<ExternalMappingEntry> ruleEntries = objectMapper.convertValue(
            rule.path("entries"), new TypeReference<List<ExternalMappingEntry>>() { }
        );
        List<VoucherEntryAuxiliaryRequest> requestedAuxiliaries = restoreAuxiliaries(source.mappingSnapshot());
        Map<Integer, List<VoucherEntryAuxiliaryRequest>> auxiliariesByRule = new LinkedHashMap<>();
        try (ExternalVoucherWriteScope parent =
                tenantTableRouteService.currentExternalDocumentVoucherWrite(target);
             AccountingBusinessReadScope readScope =
                tenantTableRouteService.currentVoucherValidationRead(parent, request.year())) {
            for (ExternalMappingEntry entry : ruleEntries) {
                subjectGuard.validate(readScope, entry.subjectCode(), entry.subjectVersionCode());
                auxiliariesByRule.put(entry.sequence(), voucherService.filterExternalAuxiliaries(
                    readScope, entry.subjectCode(), requestedAuxiliaries
                ));
            }
            List<VoucherEntryRequest> entries = request.entries().stream()
                .map(entry -> new VoucherEntryRequest(
                    entry.subjectCode(), entry.summary(), entry.debitAmount(), entry.creditAmount(),
                    auxiliariesByRule.getOrDefault(entry.sourceRuleEntrySequence(), entry.auxiliaries()),
                    entry.cashFlowItemKey(), entry.sourceLineNo(), entry.sourceAggregationKey(),
                    entry.sourceRuleEntrySequence(), entry.sourceLineNos()
                ))
                .toList();
            return new VoucherCreateRequest(request.tenantCode(), request.year(), request.month(), null,
                request.voucherType(), request.voucherDate(), request.summary(), request.source(), request.sourceNo(),
                request.sourceVersion(), entries);
        }
    }

    private List<VoucherEntryAuxiliaryRequest> restoreAuxiliaries(String mappingSnapshot) {
        JsonNode root = readSnapshot(mappingSnapshot, "编码映射");
        JsonNode dimensions = root.path("dimensions");
        if (!dimensions.isArray()) return List.of();
        List<VoucherEntryAuxiliaryRequest> values = new ArrayList<>();
        for (JsonNode item : dimensions) {
            String dimCode = item.path("targetDimensionCode").asText("");
            String valueCode = item.path("targetValueCode").asText("");
            if (!dimCode.isBlank() && !valueCode.isBlank()) {
                values.add(new VoucherEntryAuxiliaryRequest(dimCode, valueCode));
            }
        }
        return List.copyOf(values);
    }

    private JsonNode readSnapshot(String raw, String label) {
        try {
            return objectMapper.readTree(raw == null || raw.isBlank() ? "{}" : raw);
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new BusinessException(4876, "最新已受理" + label + "快照无法读取", HttpStatus.CONFLICT);
        }
    }

    ExternalDocumentService(ExternalMappingRuleService mappingRules, ExternalSubjectGuard subjectGuard, VoucherService voucherService,
                            ExternalDocumentRepository repository, AuditService auditService, NoticeService noticeService, AuthUserRepository users,
                            AccountingPeriodService periodService, ExternalCodeMappingRepository codeMappingRepository,
                            ExternalUnknownCodePolicyService unknownCodePolicies, AuxiliaryRepository auxiliaryRepository,
                            EmployeeService employeeService) {
        this.mappingRules = mappingRules;
        this.subjectGuard = subjectGuard;
        this.voucherService = voucherService;
        this.repository = repository;
        this.auditService = auditService;
        this.noticeService = noticeService;
        this.users = users;
        this.periodService = periodService;
        this.codeMappingRepository = codeMappingRepository;
        this.unknownCodePolicies = unknownCodePolicies;
        this.fixtureAuxiliaryRepository = auxiliaryRepository;
        this.auxiliaryService = null;
        this.employeeService = employeeService;
        this.commandService = null;
        this.tenantTableRouteService = null;
        this.failureEventRecorder = null;
        this.ruleRuntime = null;
        this.rejectedSuggestionTransaction = null;
    }

    private TransactionTemplate newRequiresNewTransaction(PlatformTransactionManager transactionManager) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    ExternalDocumentResponse create(ExternalDocumentRequest request) {
        return create(request, null);
    }

    ExternalDocumentResponse create(ExternalDocumentRequest request, byte[] rawBody) {
        return execute(request, rawBody, principal());
    }

    ExternalDocumentResponse reprocess(
        ExternalDocumentRequest request,
        byte[] rawBody,
        ExternalApiPrincipal principal
    ) {
        return execute(request, rawBody, principal);
    }

    ExternalDocumentResponse reprocessInternal(ExternalDocumentRequest request, byte[] rawBody,
        ExternalRequestEventRepository.ExternalRequestEvent event, JwtUserPrincipal operator) {
        try {
            return executeInternalAttempt(request, rawBody, event, operator).response();
        } catch (RuntimeException failure) {
            throw recordInternalFailureAndTranslate(request, rawBody, event, operator, failure);
        }
    }

    private ExternalDocumentResponse execute(
        ExternalDocumentRequest request,
        byte[] rawBody,
        ExternalApiPrincipal principal
    ) {
        try {
            return executeAttempt(request, rawBody, principal);
        } catch (RuntimeException exception) {
            throw recordFailureAndTranslate(request, rawBody, principal, exception);
        }
    }

    /** 异常中心拥有主事务；失败记录须等待该事务明确回滚。 */
    ExternalDocumentResponse reprocessInMainTransaction(
        ExternalDocumentRequest request, byte[] rawBody, ExternalApiPrincipal principal
    ) {
        return executeAttempt(request, rawBody, principal);
    }

    InternalReprocessResult reprocessInternalInMainTransaction(ExternalDocumentRequest request, byte[] rawBody,
        ExternalRequestEventRepository.ExternalRequestEvent event, JwtUserPrincipal operator) {
        return executeInternalAttempt(request, rawBody, event, operator);
    }

    record InternalReprocessResult(ExternalDocumentResponse response, Long newlyClaimedEventId) {}

    private InternalReprocessResult executeInternalAttempt(ExternalDocumentRequest request, byte[] rawBody,
        ExternalRequestEventRepository.ExternalRequestEvent event, JwtUserPrincipal operator) {
        if (commandService == null || tenantTableRouteService == null) {
            throw new TenantLifecycleFenceException("生产异常重处理命令服务未装配");
        }
        ExternalDocumentCommandService.InternalRecoverySource source =
            commandService.issueInternalRecoverySource(event, operator);
        var response = commandService.handleInternalReprocess(request, source, operator, rawBody,
            accountingActions(request, ExternalDocumentExecutionContext.internal(source, operator)));
        return new InternalReprocessResult(response, source.newlyClaimedEventId());
    }

    private ExternalDocumentResponse executeAttempt(
        ExternalDocumentRequest request, byte[] rawBody, ExternalApiPrincipal principal
    ) {
        if (commandService == null && tenantTableRouteService != null) {
            throw new TenantLifecycleFenceException("生产外部单据命令服务未装配");
        }
        if (commandService == null) {
            validate(request, principal);
            return switch (request.action().trim()) {
                case "create" -> repository.find(principal.tenantCode(), request.source().trim(), request.sourceNo().trim())
                    .map(existing -> response(existing, true)).orElseGet(() -> createNew(request, principal));
                case "update" -> update(request, principal);
                case "cancel" -> cancel(request, principal);
                default -> throw new BusinessException(4825, "action 仅支持 create、update 或 cancel", HttpStatus.BAD_REQUEST);
            };
        }
        ExternalDocumentAccountingActions accounting = accountingActions(request, principal);
        return switch (request.action().trim().toLowerCase()) {
                case "create" -> commandService.handleCreate(request, principal, rawBody, accounting);
                case "update" -> commandService.handleUpdate(request, principal, rawBody, accounting);
                case "cancel" -> commandService.handleCancel(request, principal, rawBody, accounting);
                default -> throw new BusinessException(4825, "action 仅支持 create、update 或 cancel", HttpStatus.BAD_REQUEST);
            };
    }

    /** 普通接口和异常中心复用相同的安全记录与错误翻译。 */
    RuntimeException recordFailureAndTranslate(
        ExternalDocumentRequest request, byte[] rawBody, ExternalApiPrincipal principal, RuntimeException failure
    ) {
        if (failure instanceof BusinessException exception) {
            consumeUnknownDimensionNotice(exception);
            if (failureEventRecorder != null) {
                try {
                    failureEventRecorder.recordIfIdentifiableBusinessRejection(
                        request, principal, rawBody, failureForFailureRecorder(exception),
                        auxiliaryLookupTarget(exception)
                    );
                } catch (RuntimeException recorderFailure) {
                    if (isRecordableBusinessRejection(exception)) {
                        BusinessException retryable = new BusinessException(
                            ExternalFailureEventRecorder.TECHNICAL_FAILURE_BUSINESS_CODE,
                            "外部接口临时不可用，请重试",
                            HttpStatus.SERVICE_UNAVAILABLE
                        );
                        retryable.addSuppressed(new IllegalStateException("外部业务拒绝事件保存失败"));
                        return retryable;
                    }
                    exception.addSuppressed(new IllegalStateException("外部业务拒绝事件保存失败"));
                }
            }
            return exception;
        } else {
            boolean recorderFailed = false;
            if (failureEventRecorder != null) {
                try {
                    failureEventRecorder.recordTechnicalFailure(request, principal, rawBody, failure);
                } catch (RuntimeException recorderFailure) {
                    failure.addSuppressed(new IllegalStateException("外部技术失败事件保存失败"));
                    recorderFailed = true;
                }
            }
            if (commandService != null) {
                BusinessException retryable = new BusinessException(
                    ExternalFailureEventRecorder.TECHNICAL_FAILURE_BUSINESS_CODE,
                    "外部接口临时不可用，请重试",
                    HttpStatus.SERVICE_UNAVAILABLE
                );
                if (recorderFailed) {
                    retryable.addSuppressed(new IllegalStateException("外部技术失败事件保存失败"));
                }
                return retryable;
            }
            return failure;
        }
    }

    RuntimeException recordInternalFailureAndTranslate(ExternalDocumentRequest request, byte[] rawBody,
        ExternalRequestEventRepository.ExternalRequestEvent event, JwtUserPrincipal operator,
        RuntimeException failure) {
        if (failure instanceof BusinessException exception) {
            consumeUnknownDimensionNotice(exception);
            if (failureEventRecorder != null && commandService != null) {
                try {
                    var source = commandService.issueInternalRecoverySource(event, operator);
                    failureEventRecorder.recordInternalBusinessRejection(
                        request, source, rawBody, failureForFailureRecorder(exception),
                        auxiliaryLookupTarget(exception));
                } catch (RuntimeException recorderFailure) {
                    if (isRecordableBusinessRejection(exception)) {
                        BusinessException retryable = new BusinessException(
                            ExternalFailureEventRecorder.TECHNICAL_FAILURE_BUSINESS_CODE,
                            "外部接口临时不可用，请重试", HttpStatus.SERVICE_UNAVAILABLE
                        );
                        retryable.addSuppressed(new IllegalStateException("外部业务拒绝事件保存失败"));
                        return retryable;
                    }
                    exception.addSuppressed(new IllegalStateException("外部业务拒绝事件保存失败"));
                }
            }
            return exception;
        }
        boolean recorderFailed = false;
        if (failureEventRecorder != null && commandService != null) {
            try {
                var source = commandService.issueInternalRecoverySource(event, operator);
                failureEventRecorder.recordInternalTechnicalFailure(request, source, rawBody, failure);
            } catch (RuntimeException recorderFailure) {
                failure.addSuppressed(new IllegalStateException("外部技术失败事件保存失败"));
                recorderFailed = true;
            }
        }
        if (commandService != null) {
            BusinessException retryable = new BusinessException(
                ExternalFailureEventRecorder.TECHNICAL_FAILURE_BUSINESS_CODE,
                "外部接口临时不可用，请重试", HttpStatus.SERVICE_UNAVAILABLE
            );
            if (recorderFailed) retryable.addSuppressed(new IllegalStateException("外部技术失败事件保存失败"));
            return retryable;
        }
        return failure;
    }

    ExternalDocumentResponse status(String sourceNo) {
        ExternalApiPrincipal principal = principal();
        if (blank(sourceNo)) {
            throw new BusinessException(4828, "source_no 不能为空", HttpStatus.BAD_REQUEST);
        }
        if (commandService != null) {
            return commandService.status(principal, sourceNo.trim(), accountingActions(null, principal));
        }
        ExternalDocumentRecord document = repository.find(principal.tenantCode(), principal.source(), sourceNo.trim())
            .orElseThrow(() -> new BusinessException(4829, "外部单据不存在", HttpStatus.NOT_FOUND));
        return response(document, true);
    }

    ExternalDocumentBatchResponse batch(List<ExternalDocumentRequest> requests) {
        if (requests == null || requests.isEmpty() || requests.size() > 100) {
            throw new BusinessException(4830, "批量推送单据数量必须在 1 到 100 条之间", HttpStatus.BAD_REQUEST);
        }
        List<ExternalDocumentBatchItemResponse> results = new ArrayList<>();
        int successCount = 0;
        for (int index = 0; index < requests.size(); index++) {
            ExternalDocumentRequest request = requests.get(index);
            try {
                results.add(ExternalDocumentBatchItemResponse.success(index, request, create(request)));
                successCount++;
            } catch (BusinessException exception) {
                results.add(ExternalDocumentBatchItemResponse.failure(index, request, exception));
            } catch (RuntimeException exception) {
                results.add(ExternalDocumentBatchItemResponse.technicalFailure(index, request));
            }
        }
        return ExternalDocumentBatchResponse.of(successCount, List.copyOf(results));
    }

    private ExternalDocumentResponse createNew(ExternalDocumentRequest request, ExternalApiPrincipal principal) {
        int year = request.bizDate().getYear();
        ExternalMappingRule rule = mappingRules.resolveEnabledForExternal(principal.tenantCode(), request.documentType().trim(), year);
        if (rule == null) {
            throw new BusinessException(4822, "单据类型" + request.documentType() + "未配置映射规则", HttpStatus.BAD_REQUEST);
        }
        rule.entries().forEach(entry -> subjectGuard.validate(principal.tenantCode(), year, entry.subjectCode(), entry.subjectVersionCode()));
        List<VoucherEntryAuxiliaryRequest> auxiliaries = resolveDimensions(request, principal);
        VoucherResponse voucher = voucherService.createFromExternal(voucherRequest(request, principal, rule, year, auxiliaries), preparer(principal));
        ExternalDocumentRecord saved = repository.save(new ExternalDocumentRecord(repository.nextId(), principal.tenantCode(), request.source().trim(),
            request.sourceNo().trim(), request.sourceVersion() == null ? 1 : request.sourceVersion(), voucher.voucherId(), voucher.status(), false, LocalDateTime.now(), LocalDateTime.now(), request.details(), request.dimensions(), request.attachments()));
        auditService.record(principal.tenantCode(), "外部单据生成待复核凭证", "外部系统接入", Long.toString(saved.documentId()), null,
            saved.source() + ":" + saved.sourceNo() + "->" + voucher.internalNo());
        return response(saved, false);
    }

    private ExternalDocumentResponse update(ExternalDocumentRequest request, ExternalApiPrincipal principal) {
        ExternalDocumentRecord current = repository.find(principal.tenantCode(), principal.source(), request.sourceNo().trim())
            .orElseThrow(() -> new BusinessException(4831, "更新的外部单据不存在", HttpStatus.NOT_FOUND));
        if (current.manualModified()) {
            notifyFinanceUsers(principal, current, "外部单据更新与人工修改冲突，请人工处理");
            throw new BusinessException(4833, "外部单据对应凭证已被人工修改，请人工处理", HttpStatus.CONFLICT);
        }
        int incomingVersion = request.sourceVersion() == null ? 1 : request.sourceVersion();
        if (incomingVersion <= current.sourceVersion()) throw new BusinessException(4832, "source_version 必须大于当前版本", HttpStatus.CONFLICT);
        VoucherResponse original = detailForLegacyFixture(current.voucherId(), principal.tenantCode());
        int year = request.bizDate().getYear();
        ExternalMappingRule rule = mappingRules.resolveEnabledForExternal(principal.tenantCode(), request.documentType().trim(), year);
        if (rule == null) throw new BusinessException(4822, "单据类型" + request.documentType() + "未配置映射规则", HttpStatus.BAD_REQUEST);
        rule.entries().forEach(entry -> subjectGuard.validate(principal.tenantCode(), year, entry.subjectCode(), entry.subjectVersionCode()));
        VoucherResponse voucher;
        try {
            List<VoucherEntryAuxiliaryRequest> auxiliaries = resolveDimensions(request, principal);
            if ("已记账".equals(original.status())) {
                voucherService.redReversalFromExternal(current.voucherId(), principal.tenantCode(), preparer(principal));
                voucher = voucherService.createDraftFromExternal(voucherRequest(request, principal, rule, year, auxiliaries), preparer(principal));
            } else {
                voucher = voucherService.updateFromExternal(current.voucherId(), voucherRequest(request, principal, rule, year, auxiliaries), principal.tenantCode());
            }
        } catch (BusinessException exception) {
            throw translateClosedPeriod(exception);
        }
        ExternalDocumentRecord saved = repository.save(current.withVoucherVersionAndStatus(voucher.voucherId(), incomingVersion, voucher.status())
            .withPayload(request.details(), request.dimensions(), request.attachments()));
        if ("已审核".equals(original.status())) {
            notifyFinanceUsers(principal, saved, "外部单据更新后退回草稿");
        } else if ("已记账".equals(original.status())) {
            notifyFinanceUsers(principal, saved, "外部单据已记账，系统已自动红冲并生成新版草稿");
        }
        auditService.record(principal.tenantCode(), "外部单据更新凭证", "外部系统接入", Long.toString(saved.documentId()), null, saved.sourceNo());
        return response(saved, false);
    }

    private ExternalDocumentResponse cancel(ExternalDocumentRequest request, ExternalApiPrincipal principal) {
        ExternalDocumentRecord current = repository.find(principal.tenantCode(), principal.source(), request.sourceNo().trim())
            .orElseThrow(() -> new BusinessException(4831, "取消的外部单据不存在", HttpStatus.NOT_FOUND));
        int incomingVersion = request.sourceVersion() == null ? 1 : request.sourceVersion();
        if (incomingVersion <= current.sourceVersion()) throw new BusinessException(4832, "source_version 必须大于当前版本", HttpStatus.CONFLICT);
        VoucherResponse voucher;
        VoucherResponse original = detailForLegacyFixture(current.voucherId(), principal.tenantCode());
        if ("已记账".equals(original.status())) {
            try {
                periodService.ensureAccountingMutationAllowed(current.tenantCode(), original.year(), original.month(), "外部取消凭证");
            } catch (BusinessException exception) {
                throw translateClosedPeriod(exception);
            }
            ExternalDocumentRecord saved = repository.save(current.withVersionAndStatus(incomingVersion, "待处理"));
            notifyFinanceUsers(principal, saved, "外部单据已取消，原凭证已记账，请人工红冲");
            auditService.record(principal.tenantCode(), "外部单据取消待人工红冲", "外部系统接入", Long.toString(saved.documentId()), null, saved.sourceNo());
            return response(saved, false);
        } else {
            try {
                voucher = voucherService.voidFromExternal(current.voucherId(), principal.tenantCode());
            } catch (BusinessException exception) {
                throw translateClosedPeriod(exception);
            }
        }
        ExternalDocumentRecord saved = repository.save(current.withVoucherVersionAndStatus(voucher.voucherId(), incomingVersion, voucher.status()));
        if ("已审核".equals(original.status())) notifyFinanceUsers(principal, saved, "外部单据已取消并作废凭证");
        auditService.record(principal.tenantCode(), "外部单据取消凭证", "外部系统接入", Long.toString(saved.documentId()), null, saved.sourceNo());
        return response(saved, false);
    }

    private VoucherCreateRequest voucherRequest(ExternalDocumentRequest request, ExternalApiPrincipal principal, ExternalMappingRule rule, int year,
                                               List<VoucherEntryAuxiliaryRequest> auxiliaries) {
        return voucherRequest(request, ExternalDocumentExecutionContext.external(principal), rule, year, auxiliaries,
            null);
    }

    private VoucherCreateRequest voucherRequest(ExternalDocumentRequest request,
        ExternalDocumentExecutionContext origin, ExternalMappingRule rule, int year,
        List<VoucherEntryAuxiliaryRequest> auxiliaries) {
        return voucherRequest(request, origin, rule, year, auxiliaries, null);
    }

    private VoucherCreateRequest voucherRequest(ExternalDocumentRequest request,
        ExternalDocumentExecutionContext origin, ExternalMappingRule rule, int year,
        List<VoucherEntryAuxiliaryRequest> auxiliaries, AccountingBusinessReadScope readScope) {
        List<VoucherEntryRequest> entries = new ArrayList<>();
        for (ExternalMappingEntry entry : rule.entries()) {
            List<VoucherEntryAuxiliaryRequest> entryAuxiliaries = readScope == null
                ? voucherService.filterExternalAuxiliaries(origin.tenantCode(), year, entry.subjectCode(), auxiliaries)
                : voucherService.filterExternalAuxiliaries(readScope, entry.subjectCode(), auxiliaries);
            List<ExternalCalculatedAmount> calculatedAmounts = new ExternalMappingAmountCalculator().calculateLines(
                entry.amountSource(), entry.aggregation(), entry.groupBy(), request.details(),
                request.amount(), request.taxAmount(), entry.fixedAmount()
            );
            for (ExternalCalculatedAmount calculated : calculatedAmounts) {
                BigDecimal value = calculated.amount();
                entries.add(new VoucherEntryRequest(
                    entry.subjectCode(), renderSummary(entry.summaryTemplate(), request),
                    "DEBIT".equals(entry.direction()) ? value : BigDecimal.ZERO,
                    "CREDIT".equals(entry.direction()) ? value : BigDecimal.ZERO, entryAuxiliaries, null,
                    externalSourceLineNo(entry, calculated.key()),
                    externalSourceAggregationKey(entry, calculated.key()),
                    entry.sequence(), calculated.sourceLineNos()
                ));
            }
        }
        return new VoucherCreateRequest(
            origin.tenantCode(), year, request.bizDate().getMonthValue(), null, rule.voucherType(),
            request.bizDate(), request.summary(), origin.sourceCode(), request.sourceNo().trim(),
            request.sourceVersion() == null ? 1 : request.sourceVersion(), entries
        );
    }

    private String externalSourceLineNo(ExternalMappingEntry entry, String calculatedKey) {
        return ExternalRuleAggregation.from(entry.aggregation()) == ExternalRuleAggregation.EACH_LINE
            ? calculatedKey
            : null;
    }

    private String externalSourceAggregationKey(ExternalMappingEntry entry, String calculatedKey) {
        return ExternalRuleAggregation.from(entry.aggregation()) == ExternalRuleAggregation.DOCUMENT
            ? "DOCUMENT"
            : calculatedKey;
    }

    private ExternalDocumentAccountingActions accountingActions(
        ExternalDocumentRequest request,
        ExternalApiPrincipal principal
    ) {
        return accountingActions(request, ExternalDocumentExecutionContext.external(principal));
    }

    private ExternalDocumentAccountingActions accountingActions(
        ExternalDocumentRequest request,
        ExternalDocumentExecutionContext origin
    ) {
        return new ExternalDocumentAccountingActions() {
            private VoucherCreateRequest preparedRequest;
            private ExternalMappingRule selectedRule;
            private ExternalRuleVersion selectedRuleVersion;
            private ExternalRuleExecutionPlan selectedPlan;
            private List<VoucherEntryAuxiliaryRequest> resolvedAuxiliaries = List.of();
            private List<ExternalCodeMapping> resolvedMappings = List.of();
            private NoticePublishIntent preparedNoticeIntent;

            @Override
            public boolean referenceOnly() {
                return plan().accountingRule() == null;
            }

            @Override
            public VoucherSnapshot createPending() {
                return snapshot(runAccounting(() -> voucherService.createFromExternal(prepared(), preparer(origin))));
            }

            @Override
            public VoucherSnapshot createPending(ExternalDocumentCommandService.VoucherWriteTarget target) {
                return snapshot(runAccounting(() -> voucherService.createFromExternal(
                    prepared(target), preparer(origin), target
                )));
            }

            @Override
            public VoucherSnapshot detail(long voucherId) {
                return snapshot(detailForLegacyFixture(voucherId, origin.tenantCode()));
            }

            @Override
            public VoucherSnapshot detail(ExternalDocumentCommandService.VoucherReadTarget target) {
                return snapshot(voucherService.detailForExternal(target));
            }

            @Override
            public VoucherSnapshot update(long voucherId) {
                return snapshot(runAccounting(() -> voucherService.updateFromExternal(
                    voucherId, prepared(), origin.tenantCode()
                )));
            }

            @Override
            public VoucherSnapshot update(ExternalDocumentCommandService.VoucherWriteTarget target) {
                return snapshot(runAccounting(() -> voucherService.updateFromExternal(target, prepared(target))));
            }

            @Override
            public VoucherSnapshot voidVoucher(long voucherId) {
                return snapshot(runAccounting(() -> voucherService.voidFromExternal(voucherId, origin.tenantCode())));
            }

            @Override
            public VoucherSnapshot voidVoucher(ExternalDocumentCommandService.VoucherWriteTarget target) {
                return snapshot(runAccounting(() -> voucherService.voidFromExternal(target)));
            }

            @Override
            public VoucherSnapshot createReversal(long voucherId) {
                return snapshot(runAccounting(() -> voucherService.redReversalFromExternal(
                    voucherId, origin.tenantCode(), preparer(origin)
                )));
            }

            @Override
            public VoucherSnapshot createReversal(ExternalDocumentCommandService.VoucherWriteTarget target) {
                return snapshot(runAccounting(() -> voucherService.redReversalFromExternal(
                    target, preparer(origin)
                )));
            }

            @Override
            public VoucherSnapshot createReplacement() {
                return snapshot(runAccounting(() -> voucherService.createDraftFromExternal(prepared(), preparer(origin))));
            }

            @Override
            public VoucherSnapshot createReplacement(ExternalDocumentCommandService.VoucherWriteTarget target) {
                return snapshot(runAccounting(() -> voucherService.createDraftFromExternal(
                    prepared(target), preparer(origin), target
                )));
            }

            @Override
            public Object ruleSnapshot() {
                ExternalRuleExecutionPlan resolved = plan();
                if (resolved.accountingRule() == null) {
                    return Map.of(
                        "accountingImpact", "REFERENCE_ONLY",
                        "documentType", request.documentType(),
                        "schemaVersion", request.schemaVersion() == null ? 1 : request.schemaVersion()
                    );
                }
                return selectedRuleVersion == null ? selectedRule : selectedRuleVersion;
            }

            @Override
            public Object subjectSnapshot() {
                if (plan().accountingRule() == null) return Map.of("entries", List.of());
                return Map.of("entries", selectedRule.entries().stream().map(entry -> {
                    Map<String, Object> value = new LinkedHashMap<>();
                    value.put("sequence", entry.sequence());
                    value.put("subjectCode", entry.subjectCode());
                    value.put("subjectVersionCode", entry.subjectVersionCode());
                    value.put("direction", entry.direction());
                    return value;
                }).toList());
            }

            @Override
            public Object mappingSnapshot() {
                if (plan().accountingRule() == null) return Map.of("dimensions", List.of());
                List<ExternalDocumentDimension> dimensions = request.dimensions() == null
                    ? List.of()
                    : request.dimensions();
                List<Map<String, Object>> values = new ArrayList<>();
                for (int index = 0; index < dimensions.size(); index++) {
                    ExternalDocumentDimension incoming = dimensions.get(index);
                    VoucherEntryAuxiliaryRequest resolved = index < resolvedAuxiliaries.size()
                        ? resolvedAuxiliaries.get(index)
                        : null;
                    Map<String, Object> value = new LinkedHashMap<>();
                    ExternalCodeMapping mapping = index < resolvedMappings.size()
                        ? resolvedMappings.get(index)
                        : null;
                    value.put("dimensionType", incoming.dimensionType());
                    value.put("externalCode", incoming.externalCode());
                    value.put("mappingId", mapping == null ? null : mapping.mappingId());
                    value.put("targetDimensionCode", resolved == null ? null : resolved.dimCode());
                    value.put("targetValueCode", resolved == null ? null : resolved.valueCode());
                    values.add(value);
                }
                return Map.of("dimensions", List.copyOf(values));
            }

            private VoucherCreateRequest prepared() {
                return prepared(null);
            }

            private VoucherCreateRequest prepared(ExternalDocumentCommandService.VoucherWriteTarget target) {
                if (preparedRequest != null) return preparedRequest;
                if (target != null) {
                    if (tenantTableRouteService == null) {
                        throw new TenantLifecycleFenceException("生产外部凭证通知来源路由未装配");
                    }
                    try (TenantTableRouteService.ExternalVoucherWriteScope proof =
                        tenantTableRouteService.currentExternalDocumentVoucherWrite(target)) {
                        preparedNoticeIntent = tenantTableRouteService.issueExternalDocumentNoticeIntent(proof);
                        try (AuxiliaryTargetLookup lookup = externalTargetLookup(proof, target)) {
                            return prepareResolvedRequest(proof, lookup);
                        }
                    }
                } else if (tenantTableRouteService != null || commandService != null) {
                    throw new TenantLifecycleFenceException("生产外部凭证回调缺少签发通知来源的目标");
                }
                try (AuxiliaryTargetLookup lookup = fixtureTargetLookup(origin.tenantCode())) {
                    return prepareResolvedRequest(null, lookup);
                }
            }

            private VoucherCreateRequest prepareResolvedRequest(ExternalVoucherWriteScope parent,
                AuxiliaryTargetLookup lookup) {
                ExternalMappingRule rule = plan().accountingRule();
                if (rule == null) {
                    throw new BusinessException(4822, "仅业务参考单据类型不生成凭证", HttpStatus.UNPROCESSABLE_ENTITY);
                }
                List<ExternalCodeMapping> mappings = resolveMappings(request, origin, preparedNoticeIntent, lookup);
                List<VoucherEntryAuxiliaryRequest> auxiliaries = new ArrayList<>();
                for (ExternalCodeMapping mapping : mappings) {
                    AuxiliaryService.TargetValue targetValue = lookup.findById(mapping.targetValueId()).orElse(null);
                    if (targetValue == null || !targetValue.enabled()
                        || !mapping.dimensionType().equals(targetValue.dimCode())) {
                        throw new BusinessException(
                            4846, "外部维度映射目标不可用：" + mapping.externalCode(),
                            HttpStatus.UNPROCESSABLE_ENTITY
                        );
                    }
                    auxiliaries.add(new VoucherEntryAuxiliaryRequest(mapping.dimensionType(), targetValue.valueCode()));
                }
                resolvedAuxiliaries = List.copyOf(auxiliaries);
                resolvedMappings = List.copyOf(mappings);
                int year = request.bizDate().getYear();
                if (parent == null) {
                    rule.entries().forEach(entry -> subjectGuard.validate(
                        origin.tenantCode(), year, entry.subjectCode(), entry.subjectVersionCode()
                    ));
                    preparedRequest = voucherRequest(request, origin, rule, year, resolvedAuxiliaries);
                    return preparedRequest;
                }
                try (AccountingBusinessReadScope readScope = tenantTableRouteService.currentVoucherValidationRead(
                    parent, year)) {
                    rule.entries().forEach(entry -> subjectGuard.validate(
                        readScope, entry.subjectCode(), entry.subjectVersionCode()
                    ));
                    preparedRequest = voucherRequest(request, origin, rule, year, resolvedAuxiliaries, readScope);
                }
                return preparedRequest;
            }

            private ExternalRuleExecutionPlan plan() {
                if (selectedPlan != null) return selectedPlan;
                if (request == null) {
                    throw new BusinessException(4822, "外部单据请求不能为空", HttpStatus.BAD_REQUEST);
                }
                int year = request.bizDate().getYear();
                ExternalRuleExecutionPlan resolved;
                if (ruleRuntime == null) {
                    ExternalMappingRule rule = mappingRules.resolveEnabledForExternal(
                        origin.tenantCode(), request.documentType().trim(), year
                    );
                    resolved = new ExternalRuleExecutionPlan(null, rule);
                } else {
                    try {
                        resolved = ruleRuntime.validateAndResolveIfConfigured(
                            origin.tenantCode(), origin.sourceCode(), request
                        );
                        if (resolved == null) {
                            throw new BusinessException(
                                4822, "单据类型" + request.documentType() + "未配置已发布映射规则",
                                HttpStatus.UNPROCESSABLE_ENTITY
                            );
                        }
                    } catch (IllegalArgumentException exception) {
                        throw new BusinessException(4822, exception.getMessage(), HttpStatus.UNPROCESSABLE_ENTITY);
                    }
                }
                selectedPlan = resolved;
                selectedRuleVersion = resolved.version();
                selectedRule = resolved.accountingRule();
                return selectedPlan;
            }

            private VoucherSnapshot snapshot(VoucherResponse value) {
                return new VoucherSnapshot(
                    value.voucherId(), existingReceiptNumber(value), value.formalNo(), value.status(), value.year(), value.month()
                );
            }

            private VoucherResponse runAccounting(java.util.function.Supplier<VoucherResponse> operation) {
                try {
                    return operation.get();
                } catch (BusinessException exception) {
                    throw translateClosedPeriod(exception);
                }
            }
        };
    }

    private String preparer(ExternalApiPrincipal principal) {
        return preparer(ExternalDocumentExecutionContext.external(principal));
    }

    private String preparer(ExternalDocumentExecutionContext origin) {
        return origin.preparerName() == null || origin.preparerName().isBlank()
            ? "外部系统-" + origin.systemName()
            : origin.preparerName().trim();
    }

    private List<VoucherEntryAuxiliaryRequest> resolveDimensions(
        ExternalDocumentRequest request,
        ExternalApiPrincipal principal
    ) {
        ExternalDocumentExecutionContext origin = ExternalDocumentExecutionContext.external(principal);
        try (AuxiliaryTargetLookup lookup = fixtureTargetLookup(principal.tenantCode())) {
            List<ExternalCodeMapping> mappings = resolveMappings(request, origin, null, lookup);
            List<VoucherEntryAuxiliaryRequest> result = new ArrayList<>();
            for (ExternalCodeMapping mapping : mappings) {
                AuxiliaryService.TargetValue target = lookup.findById(mapping.targetValueId()).orElse(null);
                if (target == null || !target.enabled() || !mapping.dimensionType().equals(target.dimCode())) {
                    throw new BusinessException(4846, "外部维度映射目标不可用：" + mapping.externalCode(),
                        HttpStatus.UNPROCESSABLE_ENTITY);
                }
                result.add(new VoucherEntryAuxiliaryRequest(mapping.dimensionType(), target.valueCode()));
            }
            return List.copyOf(result);
        }
    }

    private List<ExternalCodeMapping> resolveMappings(ExternalDocumentRequest request, ExternalApiPrincipal principal) {
        return resolveMappings(request, ExternalDocumentExecutionContext.external(principal));
    }

    private List<ExternalCodeMapping> resolveMappings(ExternalDocumentRequest request,
        ExternalDocumentExecutionContext origin) {
        try (AuxiliaryTargetLookup lookup = fixtureTargetLookup(origin.tenantCode())) {
            return resolveMappings(request, origin, null, lookup);
        }
    }

    private List<ExternalCodeMapping> resolveMappings(ExternalDocumentRequest request,
        ExternalDocumentExecutionContext origin, NoticePublishIntent noticeIntent) {
        try (AuxiliaryTargetLookup lookup = fixtureTargetLookup(origin.tenantCode())) {
            return resolveMappings(request, origin, noticeIntent, lookup);
        }
    }

    private List<ExternalCodeMapping> resolveMappings(ExternalDocumentRequest request,
        ExternalDocumentExecutionContext origin, NoticePublishIntent noticeIntent, AuxiliaryTargetLookup lookup) {
        if (request.dimensions() == null || request.dimensions().isEmpty()) return List.of();
        List<ExternalCodeMapping> result = new ArrayList<>();
        for (ExternalDocumentDimension dimension : request.dimensions()) {
            String policyType = dimension.dimensionType() == null ? "" : dimension.dimensionType().trim();
            String type = auxiliaryDimensionType(policyType);
            String externalCode = dimension.externalCode() == null ? "" : dimension.externalCode().trim();
            if (type.isBlank() || externalCode.isBlank()) throw new BusinessException(4843, "外部维度缺少 dimension_type 或 external_code", HttpStatus.BAD_REQUEST);
            ExternalCodeMapping mapping = codeMappingRepository.findByKey(origin.tenantCode(), origin.sourceCode(), type, externalCode).orElse(null);
            if (mapping == null) {
                mapping = matchOrCreateMapping(origin, dimension, policyType, type, externalCode,
                    noticeIntent, lookup);
            }
            if (!"ACTIVE".equalsIgnoreCase(mapping.status())) {
                throw new BusinessException(
                    4845, "外部编码映射待人工确认：" + type + ":" + externalCode,
                    HttpStatus.UNPROCESSABLE_ENTITY
                );
            }
            result.add(mapping);
        }
        return List.copyOf(result);
    }

    private ExternalCodeMapping matchOrCreateMapping(ExternalDocumentExecutionContext origin,
        ExternalDocumentDimension dimension, String policyType, String type, String externalCode,
        NoticePublishIntent noticeIntent, AuxiliaryTargetLookup lookup) {
        ExternalCodeMapping existing = findMappingByKey(origin, type, externalCode);
        if (existing != null) return existing;
        if ("EMPLOYEE".equals(type) && dimension.wxUserId() != null && !dimension.wxUserId().isBlank()) {
                EmployeeRecord existingEmployee = employeeService.findByWxUserId(origin.tenantCode(), dimension.wxUserId().trim())
                    .orElse(null);
                if (existingEmployee != null) {
                    AuxiliaryService.TargetValue employeeValue = lookup.findByCode(
                        type, existingEmployee.auxiliaryValueCode()).filter(AuxiliaryService.TargetValue::enabled)
                        .orElse(null);
                    if (employeeValue != null) {
                        return suggestMapping(
                            origin, dimension, type, externalCode, employeeValue,
                            "企业微信ID匹配", "企业微信ID命中既有员工，仅形成待确认建议", noticeIntent, lookup
                        );
                    }
                }
            }
        String wecomCode = wecomPriorityCode(dimension, type);
        if (!wecomCode.isBlank()) {
            AuxiliaryService.TargetValue wecomTarget = lookup.findByCode(type, wecomCode).orElse(null);
            if (wecomTarget != null && wecomTarget.enabled()) {
                return suggestMapping(
                    origin, dimension, type, externalCode, wecomTarget,
                    "企业微信ID匹配", "企业微信ID命中既有部门，仅形成待确认建议", noticeIntent, lookup
                );
            }
        }
        List<AuxiliaryService.TargetValue> candidates = lookup.list(type).stream()
            .filter(AuxiliaryService.TargetValue::enabled)
            .filter(value -> dimension.name() != null && !dimension.name().isBlank() && value.valueName() != null
                && value.valueName().toLowerCase().contains(dimension.name().trim().toLowerCase()))
            .toList();
        if (candidates.size() > 1) {
            throw unknownDimensionFailure(origin, dimension, 4844,
                "外部维度名称匹配到多个候选：" + externalCode,
                "外部维度名称匹配到多个候选，请手工维护编码映射", noticeIntent);
        }
        if (candidates.size() == 1) {
            AuxiliaryService.TargetValue candidate = candidates.getFirst();
            return suggestMapping(
                origin, dimension, type, externalCode, candidate,
                "名称唯一匹配", "外部维度名称唯一匹配到候选 " + candidate.valueCode() + "，仅形成待确认建议",
                noticeIntent, lookup
            );
        }
        String notificationContent;
        if (unknownCodePolicies.shouldAutoCreate(origin.tenantCode(), policyType)) {
            // 兼容读取到历史策略时也必须按当前正式设计失败关闭，外部路径不得创建主数据。
            notificationContent = "历史自动创建策略已停用，请确认正式编码映射";
        } else {
            notificationContent = "未知外部编码已阻止，请配置编码映射";
        }
        throw unknownDimensionFailure(
            origin,
            dimension,
            4845,
            "未知外部编码：" + policyType + ":" + externalCode,
            notificationContent,
            noticeIntent
        );
    }

    private AuxiliaryTargetLookup externalTargetLookup(ExternalVoucherWriteScope parent,
        ExternalDocumentCommandService.VoucherWriteTarget target) {
        if (parent == null || target == null || auxiliaryService == null || commandService == null) {
            throw new TenantLifecycleFenceException("外部凭证辅助值读取来源未初始化");
        }
        return new AuxiliaryTargetLookup() {
            @Override
            public Optional<AuxiliaryService.TargetValue> findById(long valueId) {
                return auxiliaryService.findExternalTargetById(parent, valueId);
            }

            @Override
            public Optional<AuxiliaryService.TargetValue> findByCode(String dimCode, String valueCode) {
                return auxiliaryService.findExternalTargetByCode(parent, dimCode, valueCode);
            }

            @Override
            public List<AuxiliaryService.TargetValue> list(String dimCode) {
                return auxiliaryService.listExternalTargets(parent, dimCode);
            }

            @Override
            public AuxiliaryLookupTarget issueLookupTarget(long valueId, String dimCode, String valueCode) {
                return commandService.issueAuxiliaryLookupTarget(target, valueId, dimCode, valueCode);
            }
        };
    }

    private AuxiliaryTargetLookup fixtureTargetLookup(String tenantCode) {
        if (tenantCode == null || tenantCode.isBlank() || fixtureAuxiliaryRepository == null) {
            throw new TenantLifecycleFenceException("辅助值隔离夹具未初始化");
        }
        return new AuxiliaryTargetLookup() {
            @Override
            public Optional<AuxiliaryService.TargetValue> findById(long valueId) {
                return fixtureAuxiliaryRepository.findValue(tenantCode, valueId).map(ExternalDocumentService.this::fixtureTarget);
            }

            @Override
            public Optional<AuxiliaryService.TargetValue> findByCode(String dimCode, String valueCode) {
                return fixtureAuxiliaryRepository.findValueByCode(tenantCode, dimCode, valueCode)
                    .map(ExternalDocumentService.this::fixtureTarget);
            }

            @Override
            public List<AuxiliaryService.TargetValue> list(String dimCode) {
                List<AuxiliaryValueRecord> values = fixtureAuxiliaryRepository.findValues(tenantCode, dimCode);
                if (values == null) throw new TenantLifecycleFenceException("隔离夹具辅助值列表缺失");
                return values.stream().map(ExternalDocumentService.this::fixtureTarget).toList();
            }

            @Override
            public AuxiliaryLookupTarget issueLookupTarget(long valueId, String dimCode, String valueCode) {
                return null;
            }
        };
    }

    private AuxiliaryService.TargetValue fixtureTarget(AuxiliaryValueRecord value) {
        if (value == null || value.id() <= 0 || value.dimCode() == null || value.dimCode().isBlank()
            || value.valueCode() == null || value.valueCode().isBlank()) {
            throw new TenantLifecycleFenceException("隔离夹具辅助值事实无效");
        }
        return new AuxiliaryService.TargetValue(
            value.id(), value.dimCode(), value.valueCode(), value.valueName(), value.enabled()
        );
    }

    private interface AuxiliaryTargetLookup extends AutoCloseable {
        Optional<AuxiliaryService.TargetValue> findById(long valueId);

        Optional<AuxiliaryService.TargetValue> findByCode(String dimCode, String valueCode);

        List<AuxiliaryService.TargetValue> list(String dimCode);

        AuxiliaryLookupTarget issueLookupTarget(long valueId, String dimCode, String valueCode);

        @Override
        default void close() { }
    }

    private String wecomPriorityCode(ExternalDocumentDimension dimension, String type) {
        if ("DEPARTMENT".equals(type)) return dimension.wxDepartmentId() == null ? "" : dimension.wxDepartmentId().trim();
        return "";
    }

    private String auxiliaryDimensionType(String value) {
        String normalized = value == null ? "" : value.trim();
        return normalized.matches("CUSTOM[123]") ? normalized : normalized.toUpperCase();
    }

    private ExternalCodeMapping findMappingByKey(ExternalDocumentExecutionContext origin, String type, String externalCode) {
        return codeMappingRepository.findByTenant(origin.tenantCode()).stream()
            .filter(mapping -> mapping.source().equals(origin.sourceCode()))
            .filter(mapping -> mapping.dimensionType().equalsIgnoreCase(type))
            .filter(mapping -> mapping.externalCode().equals(externalCode))
            .filter(mapping -> "PENDING_CONFIRMATION".equalsIgnoreCase(mapping.status()))
            .findFirst()
            .orElse(null);
    }

    private ExternalCodeMapping savePendingMapping(
        ExternalDocumentExecutionContext origin, ExternalDocumentDimension dimension, String type, String externalCode,
        AuxiliaryService.TargetValue target, String matchMethod, String suggestionReason
    ) {
        if (rejectedSuggestionTransaction == null) {
            return savePendingMappingInCurrentTransaction(
                origin, dimension, type, externalCode, target, matchMethod, suggestionReason
            );
        }
        return rejectedSuggestionTransaction.execute(status -> savePendingMappingInCurrentTransaction(
            origin, dimension, type, externalCode, target, matchMethod, suggestionReason
        ));
    }

    private ExternalCodeMapping suggestMapping(
        ExternalDocumentExecutionContext origin,
        ExternalDocumentDimension dimension,
        String type,
        String externalCode,
        AuxiliaryService.TargetValue target,
        String matchMethod,
        String suggestionReason,
        NoticePublishIntent noticeIntent,
        AuxiliaryTargetLookup lookup
    ) {
        String notificationContent = suggestionReason + "，请人工确认后重处理";
        if (isNonSpringCompatibilityPath()) {
            ExternalCodeMapping suggestion = savePendingMapping(
                origin, dimension, type, externalCode, target, matchMethod, suggestionReason
            );
            notifyUnknownDimension(origin, dimension, notificationContent);
            return suggestion;
        }
        if (noticeIntent == null) throw new TenantLifecycleFenceException("外部映射建议缺少已签发通知来源");
        if (lookup == null) throw new TenantLifecycleFenceException("外部映射建议辅助目标读取来源缺失");
        AuxiliaryLookupTarget auxiliaryLookupTarget = lookup.issueLookupTarget(
            target.valueId(), target.dimCode(), target.valueCode());
        if (auxiliaryLookupTarget == null) {
            throw new TenantLifecycleFenceException("外部映射建议未能冻结真实辅助目标");
        }
        ExternalCodeMappingSuggestionRejection rejection = new ExternalCodeMappingSuggestionRejection(
            4845,
            "外部编码映射待人工确认：" + type + ":" + externalCode,
            new ExternalCodeMappingSuggestionRejection.Candidate(
                type,
                externalCode,
                dimension.name() == null ? "" : dimension.name().trim(),
                target.valueId(),
                target.valueCode(),
                matchMethod,
                suggestionReason,
                notificationContent
            )
        );
        throw new UnknownDimensionNoticeRejection(rejection,
            new UnknownDimensionNoticeIntent(noticeIntent, origin.tenantCode(), origin.sourceCode(),
                externalCode, notificationContent, auxiliaryLookupTarget));
    }

    private boolean isNonSpringCompatibilityPath() {
        return commandService == null && failureEventRecorder == null && rejectedSuggestionTransaction == null;
    }

    private boolean isRecordableBusinessRejection(BusinessException exception) {
        return exception.status() == HttpStatus.BAD_REQUEST
            || exception.status() == HttpStatus.CONFLICT
            || exception.status() == HttpStatus.UNPROCESSABLE_ENTITY;
    }

    private ExternalCodeMapping savePendingMappingInCurrentTransaction(
        ExternalDocumentExecutionContext origin, ExternalDocumentDimension dimension, String type, String externalCode,
        AuxiliaryService.TargetValue target, String matchMethod, String suggestionReason
    ) {
        ExternalCodeMapping existing = findMappingByKey(origin, type, externalCode);
        if (existing != null) return existing;
        LocalDateTime now = LocalDateTime.now();
        ExternalCodeMapping mapping = codeMappingRepository.save(ExternalCodeMapping.pendingSuggestion(
            codeMappingRepository.nextId(), origin.tenantCode(), origin.sourceCode(), type, externalCode,
            dimension.name() == null ? "" : dimension.name().trim(), target.valueId(), matchMethod, suggestionReason, now
        ));
        auditService.record(
            origin.tenantCode(), "生成外部编码映射建议", "外部系统接入", origin.sourceCode() + ":" + type + ":" + externalCode,
            null, "目标=" + target.valueCode() + ";原因=" + suggestionReason
        );
        return mapping;
    }

    private void notifyUnknownDimension(ExternalDocumentExecutionContext origin,
        ExternalDocumentDimension dimension, String content) {
        publishUnknownDimensionNotice(new UnknownDimensionNoticeIntent(
            null, origin.tenantCode(), origin.sourceCode(), dimension.externalCode(), content, null
        ));
    }

    private RuntimeException unknownDimensionFailure(ExternalDocumentExecutionContext origin,
        ExternalDocumentDimension dimension, int code, String message, String content) {
        return unknownDimensionFailure(origin, dimension, code, message, content, null);
    }

    private RuntimeException unknownDimensionFailure(ExternalDocumentExecutionContext origin,
        ExternalDocumentDimension dimension, int code, String message, String content,
        NoticePublishIntent noticeIntent) {
        UnknownDimensionNoticeIntent intent = new UnknownDimensionNoticeIntent(
            noticeIntent, origin.tenantCode(), origin.sourceCode(), dimension.externalCode(), content, null
        );
        if (isNonSpringCompatibilityPath()) {
            publishUnknownDimensionNotice(intent);
            return new BusinessException(code, message, HttpStatus.UNPROCESSABLE_ENTITY);
        }
        return new UnknownDimensionNoticeRejection(code, message, intent);
    }

    private BusinessException failureForFailureRecorder(BusinessException failure) {
        if (failure instanceof UnknownDimensionNoticeRejection rejection && rejection.failureRecorderCause() != null) {
            return rejection.failureRecorderCause();
        }
        return failure;
    }

    private AuxiliaryLookupTarget auxiliaryLookupTarget(BusinessException failure) {
        if (failure instanceof UnknownDimensionNoticeRejection rejection) {
            return rejection.intent().auxiliaryLookupTarget();
        }
        return null;
    }

    private void consumeUnknownDimensionNotice(BusinessException failure) {
        if (!(failure instanceof UnknownDimensionNoticeRejection rejection)) return;
        if (rejectedSuggestionTransaction == null) {
            throw new TenantLifecycleFenceException("未知外部编码通知事务未初始化");
        }
        rejectedSuggestionTransaction.executeWithoutResult(status -> publishUnknownDimensionNotice(rejection.intent()));
    }

    private void publishUnknownDimensionNotice(UnknownDimensionNoticeIntent intent) {
        if (intent == null) throw new TenantLifecycleFenceException("未知外部编码通知来源缺失");
        if (intent.sourceIntent() != null) {
            noticeService.publishToCurrentMembers(intent.sourceIntent(),
                "external:dimension:" + intent.sourceCode() + ":" + intent.externalCode(),
                NoticeType.EXTERNAL_CODE_PENDING_MAPPING, "外部编码需要处理", intent.content(),
                "/external-code-mappings");
            return;
        }
        if (!isNonSpringCompatibilityPath()) {
            throw new TenantLifecycleFenceException("未知外部编码通知来源意图缺失");
        }
        Runnable publish = () -> users.findByTenant(intent.tenantCode()).stream()
            .filter(user -> user.enabled() && !user.deleted())
            .filter(user -> user.roleCodes().contains("finance_manager") || user.roleCodes().contains("finance_staff"))
            .forEach(user -> noticeService.publish(
                intent.tenantCode(), user.userId(),
                "external:dimension:" + intent.sourceCode() + ":" + intent.externalCode(),
                NoticeType.EXTERNAL_CODE_PENDING_MAPPING, "外部编码需要处理", intent.content(), "/external-code-mappings"
            ));
        publish.run();
    }

    private record UnknownDimensionNoticeIntent(NoticePublishIntent sourceIntent, String tenantCode, String sourceCode,
        String externalCode, String content, AuxiliaryLookupTarget auxiliaryLookupTarget) { }

    private static final class UnknownDimensionNoticeRejection extends BusinessException {
        private final UnknownDimensionNoticeIntent intent;
        private final BusinessException failureRecorderCause;

        private UnknownDimensionNoticeRejection(int code, String message, UnknownDimensionNoticeIntent intent) {
            super(code, message, HttpStatus.UNPROCESSABLE_ENTITY);
            this.intent = intent;
            this.failureRecorderCause = null;
        }

        private UnknownDimensionNoticeRejection(BusinessException failureRecorderCause,
            UnknownDimensionNoticeIntent intent) {
            super(failureRecorderCause.code(), failureRecorderCause.getMessage(), failureRecorderCause.status());
            this.intent = intent;
            this.failureRecorderCause = failureRecorderCause;
        }

        private UnknownDimensionNoticeIntent intent() { return intent; }
        private BusinessException failureRecorderCause() { return failureRecorderCause; }
    }

    private static String existingReceiptNumber(VoucherResponse voucher) {
        return voucher.businessNo() == null ? voucher.internalNo() : voucher.businessNo();
    }

    private ExternalDocumentResponse response(ExternalDocumentRecord document, boolean idempotent) {
        VoucherResponse voucher = detailForLegacyFixture(document.voucherId(), document.tenantCode());
        String status = "待处理".equals(document.status()) ? document.status() : voucher.status();
        return new ExternalDocumentResponse(voucher.voucherId(), voucher.internalNo(), voucher.formalNo(), status, idempotent,
            document.source(), document.sourceNo(), document.sourceVersion(), document.details(), document.dimensions(), document.attachments());
    }

    private VoucherResponse detailForLegacyFixture(long voucherId, String tenantCode) {
        if (tenantTableRouteService != null) {
            throw new TenantLifecycleFenceException("生产凭证读取不能使用裸ID兼容路径");
        }
        return voucherService.detailForExternal(voucherId, tenantCode);
    }

    private void validate(ExternalDocumentRequest request, ExternalApiPrincipal principal) {
        if (request == null || blank(request.source()) || blank(request.sourceNo()) || blank(request.action())) {
            throw new BusinessException(4823, "外部单据缺少必填字段", HttpStatus.BAD_REQUEST);
        }
        if (!principal.source().equals(request.source().trim())) {
            throw new BusinessException(4824, "source 与接入凭证不匹配", HttpStatus.FORBIDDEN);
        }
        if ("cancel".equals(request.action().trim())) return;
        if (blank(request.documentType()) || request.bizDate() == null || blank(request.summary())) {
            throw new BusinessException(4823, "外部单据缺少必填字段", HttpStatus.BAD_REQUEST);
        }
        if (request.amount() == null || request.amount().signum() <= 0) {
            throw new BusinessException(4826, "amount 必须大于 0", HttpStatus.BAD_REQUEST);
        }
        if (request.taxAmount() != null && request.taxAmount().signum() < 0) {
            throw new BusinessException(4827, "tax_amount 不能小于 0", HttpStatus.BAD_REQUEST);
        }
    }

    private ExternalApiPrincipal principal() {
        Object value = SecurityContextHolder.getContext().getAuthentication() == null ? null
            : SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        if (!(value instanceof ExternalApiPrincipal principal)) {
            throw new BusinessException(4801, "外部接口鉴权失败", HttpStatus.UNAUTHORIZED);
        }
        return principal;
    }

    private String renderSummary(String template, ExternalDocumentRequest request) {
        String value = template == null || template.isBlank() ? request.summary().trim() : template;
        return value.replace("{doc_type}", request.documentType().trim()).replace("{source_no}", request.sourceNo().trim())
            .replace("{summary}", request.summary().trim());
    }
    private boolean blank(String value) { return value == null || value.isBlank(); }

    private BusinessException translateClosedPeriod(BusinessException exception) {
        if (exception.code() == 2334 || exception.code() == 2312) {
            return new BusinessException(4834, "已关账期间禁止外部自动处理，请人工处理", HttpStatus.CONFLICT);
        }
        return exception;
    }

    private record ExternalDocumentExecutionContext(
        String tenantCode, String sourceCode, String systemName, String preparerName
    ) {
        private static ExternalDocumentExecutionContext external(ExternalApiPrincipal principal) {
            if (principal == null) throw new TenantLifecycleFenceException("外部单据来源未绑定");
            return new ExternalDocumentExecutionContext(
                principal.tenantCode(), principal.source(), principal.systemName(), principal.preparerName()
            );
        }

        private static ExternalDocumentExecutionContext internal(
            ExternalDocumentCommandService.InternalRecoverySource source, JwtUserPrincipal operator
        ) {
            if (source == null || operator == null || !source.tenantCode().equals(operator.tenantCode())) {
                throw new TenantLifecycleFenceException("内部异常恢复来源未绑定");
            }
            source.requireCurrentOperator();
            return new ExternalDocumentExecutionContext(
                source.tenantCode(), source.sourceCode(), "异常中心重处理", operator.username()
            );
        }
    }

    private void notifyFinanceUsers(ExternalApiPrincipal principal, ExternalDocumentRecord document, String content) {
        if (commandService != null || tenantTableRouteService != null) {
            throw new TenantLifecycleFenceException("生产外部凭证通知必须来自签发的外部写入目标");
        }
        users.findByTenant(principal.tenantCode()).stream()
            .filter(user -> user.enabled() && !user.deleted())
            .filter(user -> user.roleCodes().contains("finance_manager"))
            .forEach(user -> noticeService.publish(principal.tenantCode(), user.userId(),
                "external:" + document.documentId() + ":" + document.sourceVersion(), NoticeType.EXTERNAL_VOUCHER_CHANGED,
                "外部凭证发生变更", content, "/vouchers?voucherId=" + document.voucherId()));
    }
}
