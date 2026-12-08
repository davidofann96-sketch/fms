package com.fms.tenant;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.asset.AssetCategoryPresetService;
import com.fms.asset.AssetCategoryService;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.audit.TenantBusinessAuditWriter.ActionFacts;
import com.fms.auxiliary.AuxiliaryPresetVersionService;
import com.fms.auxiliary.AuxiliaryService;
import com.fms.businessvoucher.FormalVoucherPresetService;
import com.fms.businessvoucher.FormalVoucherTemplateService;
import com.fms.common.exception.BusinessException;
import com.fms.notice.NoticeService;
import com.fms.period.AccountingPeriodService;
import com.fms.period.CarryForwardEnterprisePresetService;
import com.fms.period.CarryForwardPresetService;
import com.fms.printtemplate.PrintInitializationPlan;
import com.fms.printtemplate.PrintTemplateService;
import com.fms.report.ReportInitializationPlan;
import com.fms.report.ReportTemplateService;
import com.fms.security.JwtUserPrincipal;
import com.fms.subject.AccountingSubjectService;
import com.fms.subject.SubjectInitializationPlan;
import com.fms.tenant.TenantInitializationOperation.Action;
import com.fms.tenant.TenantInitializationOperation.Status;
import com.fms.tenant.TenantQueryModels.InitializationComponent;
import com.fms.tenant.TenantQueryModels.InitializationState;
import com.fms.tenant.TenantTableRouteService.InitializationWriteScope;
import com.fms.voucher.AccountingMappingProvisioner;
import com.fms.voucher.AccountingRuleProvisioner;
import com.fms.voucher.AccountingRulePresetSources;
import com.fms.voucher.VoucherTypeProvisioner;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.function.Function;
import java.util.function.Supplier;
import org.apache.ibatis.exceptions.PersistenceException;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class TenantManualInitializationService {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final EnumSet<InitializationComponent> REQUIRED_SELECTION = EnumSet.of(
        InitializationComponent.ACCOUNTING_SUBJECTS, InitializationComponent.ACCOUNTING_PERIODS,
        InitializationComponent.REPORT_TEMPLATES, InitializationComponent.REPORT_GENERATION_RULES);
    private static final String NO_CHANGE = "NO_CHANGE";
    private static final String OPENING_PERIOD = "OPENING_PERIOD";
    private static final String COMPONENTS = "COMPONENTS";

    private final TenantTableRouteService routes;
    private final TenantTransactionWriteLock writeLock;
    private final SqlSessionTemplate sessions;
    private final TenantQueryService queries;
    private final TransactionTemplate transaction;
    private final AccountingPeriodService periods;
    private final AccountingSubjectService subjects;
    private final ReportTemplateService reports;
    private final AuxiliaryService auxiliary;
    private final AssetCategoryService assetCategories;
    private final PrintTemplateService printTemplates;
    private final CarryForwardEnterprisePresetService carryForward;
    private final TenantBusinessAuditWriter audits;
    private final NoticeService notices;
    private final FormalVoucherTemplateService formalVoucherTemplates;
    private final VoucherTypeProvisioner voucherTypes;
    private final AccountingMappingProvisioner accountingMappings;
    private final AccountingRuleProvisioner accountingRules;
    private final AccountingRulePresetSources accountingRuleSources;
    private final AuxiliaryPresetVersionService auxiliaryPresetVersions;

    public TenantManualInitializationService(TenantTableRouteService routes, TenantTransactionWriteLock writeLock,
        SqlSessionTemplate sessions, TenantQueryService queries, PlatformTransactionManager manager,
        AccountingPeriodService periods, AccountingSubjectService subjects, ReportTemplateService reports, AuxiliaryService auxiliary,
        AssetCategoryService assetCategories, PrintTemplateService printTemplates, CarryForwardEnterprisePresetService carryForward,
        TenantBusinessAuditWriter audits, NoticeService notices, FormalVoucherTemplateService formalVoucherTemplates,
        VoucherTypeProvisioner voucherTypes, AccountingMappingProvisioner accountingMappings, AccountingRuleProvisioner accountingRules,
        AccountingRulePresetSources accountingRuleSources, AuxiliaryPresetVersionService auxiliaryPresetVersions) {
        this.routes = routes;
        this.writeLock = writeLock;
        this.sessions = sessions;
        this.queries = queries;
        this.periods = periods;
        this.subjects = subjects;
        this.reports = reports;
        this.auxiliary = auxiliary;
        this.assetCategories = assetCategories;
        this.printTemplates = printTemplates;
        this.carryForward = carryForward;
        this.audits = audits;
        this.notices = notices;
        this.formalVoucherTemplates = formalVoucherTemplates;
        this.voucherTypes = voucherTypes;
        this.accountingMappings = accountingMappings;
        this.accountingRules = accountingRules;
        this.accountingRuleSources = accountingRuleSources;
        this.auxiliaryPresetVersions = auxiliaryPresetVersions;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    private record SubjectOrigin(SubjectInitializationPlan source, String enterpriseVersionCode) {}

    private record SubjectMappingPlan(SubjectOrigin subjects, AuxiliaryPresetVersionService.Version platformAuxiliary,
                                      List<AccountingRulePresetSources.InitializationSource> rules) {
        private SubjectMappingPlan {
            rules = List.copyOf(rules);
        }
    }

    private record BusinessVoucherPlan(List<FormalVoucherPresetService.Preset> sources) {
        private BusinessVoucherPlan {
            sources = List.copyOf(sources);
        }
    }

    private record Command(String key, JsonNode normalizedSelection, EnumSet<InitializationComponent> effectiveSelection,
        Retry retry) {
        Action action() { return retry == null ? Action.MANUAL : Action.RETRY; }
    }

    private record Retry(InitializationComponent component, long expectedResultSeq) {}
    private record RetryBaseline(TenantInitializationFailure.Reference original, JsonNode bookSource,
        JsonNode componentSource, CurrentSelection selection) {}
    private record RecordedFailure(TenantInitializationFailure.Reference original, JsonNode bookSource, JsonNode componentSource) {}
    private record CarryForwardPlan(CarryForwardMethod method, List<TenantCreationPublishedPresets.Preset> sources,
        boolean auxiliaryTypesSelected) {
        private CarryForwardPlan {
            sources = List.copyOf(sources);
            if (method == null || sources.size() != 3 || sources.stream().anyMatch(preset -> preset.carryForwardDependencies() == null
                || preset.carryForwardDependencies().trialProofSha256() == null)
                || sources.stream().map(TenantCreationPublishedPresets.Preset::presetId).distinct().count() != 3) {
                throw TenantInitializationOperation.unavailable();
            }
        }
    }
    private record CurrentSelection(ObjectNode baseSeqs, EnumSet<InitializationComponent> pending, boolean initializedBefore) {
        boolean needs(InitializationComponent component) { return pending.contains(component); }
        boolean needsSubjects() { return needs(InitializationComponent.ACCOUNTING_SUBJECTS); }
        boolean needsReports() {
            return needs(InitializationComponent.REPORT_TEMPLATES) || needs(InitializationComponent.REPORT_GENERATION_RULES);
        }
        String mode() {
            if (pending.isEmpty()) return NO_CHANGE;
            return pending.equals(EnumSet.of(InitializationComponent.ACCOUNTING_PERIODS)) ? OPENING_PERIOD : COMPONENTS;
        }
        long nextSeq(InitializationComponent code) {
            return Math.addExact(Long.parseLong(baseSeqs.path(code.name()).textValue()), 1);
        }
    }

    public TenantInitializationOperation.Result submitManual(String tenantCode, byte[] request) {
        requireCurrentHome(tenantCode);
        return submit(tenantCode, parse(request));
    }

    public TenantInitializationOperation.Result submitRetry(String tenantCode, byte[] request) {
        requireCurrentHome(tenantCode);
        return submit(tenantCode, parseRetry(request));
    }

    private TenantInitializationOperation.Result submit(String tenantCode, Command command) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isSynchronizationActive()) throw TenantInitializationOperation.unavailable();
        try {
            Boolean executable = transaction.execute(status -> withWrite(tenantCode, command.action(), scope -> admit(scope, command)));
            if (Boolean.TRUE.equals(executable)) {
                execute(tenantCode, command);
            }
            return queries.initializationOperation(tenantCode, command.key(), command.action().name());
        } catch (TenantLifecycleFenceException | PersistenceException | DataAccessException | TransactionException failure) {
            throw TenantInitializationOperation.unavailable();
        } catch (BusinessException failure) {
            if (failure.code() == 1090) throw TenantInitializationOperation.unavailable();
            throw failure;
        }
    }

    private boolean admit(InitializationWriteScope scope, Command command) {
        var mapper = sessions.getMapper(TenantInitializationWriteMapper.class);
        String actor = Long.toString(scope.actorId());
        JsonNode stored = lockReceipt(mapper, scope, actor, command.key());
        if (stored != null) {
            var receipt = requireSameRequest(stored, actor, command);
            String mode = stored.path("executionMode").textValue();
            return receipt.status() == Status.UNKNOWN
                && (NO_CHANGE.equals(mode) || OPENING_PERIOD.equals(mode) || COMPONENTS.equals(mode));
        }

        var retry = command.retry() == null ? null : retryBaseline(mapper, scope, command.retry());
        var base = retry == null ? currentSelection(mapper, scope, command) : retry.selection();
        if (base == null) throw TenantInitializationOperation.unavailable();
        scope.bindSelectedComponents(base.pending(), command.effectiveSelection());
        var pending = JSON.createObjectNode().put("actorId", actor).put("requestKey", command.key())
            .put("action", command.action().name()).put("operationId", UUID.randomUUID().toString())
            .put("status", "PENDING").put("executionMode", base.mode());
        pending.set("baseResultSeqs", base.baseSeqs());
        if (retry == null) {
            pending.set("selectedComponents", command.normalizedSelection());
            if (!base.pending().isEmpty()) freezeRequestedSources(mapper, scope, base, pending);
        } else {
            pending.put("componentCode", command.retry().component().name())
                .put("expectedResultSeq", Long.toString(command.retry().expectedResultSeq()))
                .put("originalOperationId", retry.original().operationId());
            pending.set("openingPeriodSource", retry.bookSource());
            pending.set(TenantInitializationFailure.sourceField(command.retry().component()), retry.componentSource());
        }
        pending.putObject("resultSeqs");
        String ownerPath = "$.manualOperations.\"" + actor + "\"";
        String receiptPath = ownerPath + ".\"" + command.key() + "\"";
        if (sql(scope, () -> mapper.insertReceipt(scope, ownerPath, receiptPath, pending.toString())) != 1
            || !pending.equals(lockReceipt(mapper, scope, actor, command.key()))) {
            throw TenantInitializationOperation.unavailable();
        }
        return true;
    }

    private void freezeRequestedSources(TenantInitializationWriteMapper mapper, InitializationWriteScope scope,
        CurrentSelection base, ObjectNode pending) {
        // 账套配置给出准则、财政年度与起始自然月，客户端的选择不决定来源版。
        var source = readOpeningPeriodSource(mapper, scope);
        pending.set("openingPeriodSource", source);
        var standard = AccountingStandard.valueOf(source.path("accountingStandard").textValue());
        var selection = selectedPresets(source, standard);
        pending.put("packageDefinitionVersion", selection.definitionVersion());
        if (base.needsSubjects()) {
            int year = source.path("fiscalYear").intValue();
            try (var subjectScope = routes.currentManualSubjectInitialization(scope, year)) {
                pending.set("subjectSource", JSON.valueToTree(subjects.captureManualInitializationPlan(subjectScope, standard, year)));
            }
        }
        if (base.needsReports()) {
            var component = base.needs(InitializationComponent.REPORT_TEMPLATES)
                ? InitializationComponent.REPORT_TEMPLATES : InitializationComponent.REPORT_GENERATION_RULES;
            try (var reportScope = routes.currentManualReportInitialization(scope, component)) {
                var reportPlan = reports.captureManualInitializationPlan(reportScope, standard,
                    base.needs(InitializationComponent.REPORT_TEMPLATES));
                if (!selection.reportPresets().equals(reportPlan.sources().stream()
                    .map(ReportInitializationPlan.Source::templateCode).toList())) {
                    throw TenantInitializationOperation.unavailable();
                }
                pending.set("reportSource", JSON.valueToTree(reportPlan));
            }
        }
        if (base.needs(InitializationComponent.AUXILIARY_TYPES)) {
            pending.set("auxiliarySource", JSON.valueToTree(auxiliary.captureManualInitializationVersion(scope)));
        }
        if (base.needs(InitializationComponent.ASSET_CATEGORIES)) {
            String template = selection.assetCategoryPreset();
            pending.set("assetSource", JSON.valueToTree(assetCategories.captureManualInitializationPreset(scope, template)));
        }
        if (base.needs(InitializationComponent.VOUCHER_SUBJECT_MAPPINGS)
            || base.needs(InitializationComponent.VOUCHER_AUXILIARY_MAPPINGS)
            || base.needs(InitializationComponent.VOUCHER_RULES)) {
            var subjectOrigin = base.needsSubjects() ? new SubjectOrigin(readFrozen(pending, "subjectSource", SubjectInitializationPlan.class), null)
                : readExistingSubjectOrigin(mapper, scope, source.path("fiscalYear").intValue());
            String priorAuxiliary = base.needs(InitializationComponent.VOUCHER_RULES) && !base.needs(InitializationComponent.AUXILIARY_TYPES)
                ? existingAuxiliaryVersion(mapper, scope) : null;
            var platformAuxiliary = base.needs(InitializationComponent.AUXILIARY_TYPES)
                ? readFrozen(pending, "auxiliarySource", AuxiliaryPresetVersionService.Version.class)
                : priorAuxiliary != null ? auxiliaryPresetVersions.readFrozenVersion(priorAuxiliary)
                : base.needs(InitializationComponent.VOUCHER_AUXILIARY_MAPPINGS)
                    ? auxiliaryPresetVersions.readFrozenVersion(readExistingAuxiliaryVersion(mapper, scope))
                    : auxiliaryPresetVersions.currentForInitialization();
            var rules = selection.requireAccountingMembers().stream()
                .map(member -> accountingRuleSources.lockCurrentForInitialization(member, standard, subjectOrigin.source(), platformAuxiliary)).toList();
            var plan = JSON.valueToTree(new SubjectMappingPlan(subjectOrigin, platformAuxiliary, rules));
            if (base.needs(InitializationComponent.VOUCHER_SUBJECT_MAPPINGS)) pending.set("subjectMappingSource", plan);
            if (base.needs(InitializationComponent.VOUCHER_AUXILIARY_MAPPINGS)) pending.set("auxiliaryMappingSource", plan);
            if (base.needs(InitializationComponent.VOUCHER_RULES)) {
                requireRuleDependencies(mapper, scope, base, rules);
                if (requiresAuxiliaryMappings(rules) && !base.needs(InitializationComponent.AUXILIARY_TYPES)
                    && !platformAuxiliary.version().equals(readExistingAuxiliaryVersion(mapper, scope))) {
                    throw TenantInitializationOperation.conflict();
                }
                AccountingRuleProvisioner.requireDistinctNames(rules);
                pending.set("voucherRuleSource", plan);
            }
        }
        if (base.needs(InitializationComponent.BUSINESS_VOUCHER_TEMPLATES)) {
            try (var templateScope = routes.currentInitializationVoucherTemplates(scope)) {
                var codes = selection.businessVoucherPresets().stream().map(TenantInitializationPackages.BusinessVoucherPreset::code).toList();
                var plan = new BusinessVoucherPlan(formalVoucherTemplates.captureForInitialization(templateScope, codes));
                requireBusinessVoucherSources(selection, plan);
                pending.set("businessVoucherSource", JSON.valueToTree(plan));
            }
        }
        if (base.needs(InitializationComponent.PRINT_TEMPLATES)) {
            pending.set("printSource", JSON.valueToTree(printTemplates.captureManualInitializationPlan(scope)));
        }
        if (base.needs(InitializationComponent.CARRY_FORWARD_RULES)) {
            // 冻结三个实际08版本及其07规则、映射和模板身份，单独的08版本号不足以证明完整来源。
            var codes = selection.carryForwardPresets();
            var frozen = codes.stream().map(code -> carryForward.captureManualInitializationSource(scope, code))
                .map(TenantCreationPublishedPresets::carryForwardPreset).toList();
            pending.set("carryForwardSource", JSON.valueToTree(new CarryForwardPlan(readCarryForwardMethod(mapper, scope), frozen,
                base.baseSeqs().has(InitializationComponent.AUXILIARY_TYPES.name()))));
        }
    }

    private static TenantInitializationPackages.PublishedPresetSelection selectedPresets(JsonNode bookSource, AccountingStandard standard) {
        return TenantInitializationPackages.publishedPresetSelection(standard, bookSource.path("packageId").textValue());
    }

    private static CarryForwardMethod readCarryForwardMethod(TenantInitializationWriteMapper mapper, InitializationWriteScope scope) {
        var rows = sql(scope, () -> mapper.selectCarryForwardMethod(scope));
        if (rows == null || rows.size() != 1 || rows.getFirst() == null) throw TenantInitializationOperation.unavailable();
        try {
            return CarryForwardMethod.valueOf(rows.getFirst());
        } catch (IllegalArgumentException malformed) {
            throw TenantInitializationOperation.unavailable();
        }
    }

    private static final class Execution {
        private String operationId;
        private boolean rolledBack;
        private InitializationComponent failedComponent;
        private TenantBusinessAuditWriter.Context audit;
        private TenantBusinessAuditWriter.FailureIntent failureIntent;
        private long failureAuditId;
    }

    private void execute(String tenantCode, Command command) {
        var execution = new Execution();
        try {
            transaction.executeWithoutResult(status -> withWrite(tenantCode, command.action(), scope -> {
                try {
                    complete(scope, command, execution, false);
                } catch (RuntimeException failure) {
                    if (execution.audit != null) {
                        try {
                            var unavailable = TenantBusinessAuditWriter.FactAvailability.NOT_QUERIED;
                            execution.failureIntent = execution.audit.toFailureIntent(new TenantBusinessAuditWriter.FailureFacts(
                                new TenantBusinessAuditWriter.UnavailablePeriodFacts(unavailable),
                                new TenantBusinessAuditWriter.UnavailableOriginalStateFacts(unavailable),
                                new TenantBusinessAuditWriter.UnavailableProposedStateFacts(unavailable),
                                TenantBusinessAuditWriter.InternalFailureCategory.ROLLED_BACK_STORAGE_FAILURE));
                        } catch (RuntimeException auditUnavailable) {
                            failure.addSuppressed(auditUnavailable);
                        }
                    }
                    throw failure;
                }
                return null;
            }));
        } catch (RuntimeException failure) {
            if (execution.operationId == null || !execution.rolledBack || execution.failureIntent == null) throw failure;
            execution.failureAuditId = audits.appendFailureAfterRollback(execution.failureIntent);
            if (execution.failedComponent == null || failure instanceof BusinessException business
                && (business.code() == 1080 || business.code() == 1081)) throw failure;
            transaction.executeWithoutResult(status -> withWrite(tenantCode, command.action(), scope -> {
                complete(scope, command, execution, true);
                return null;
            }));
        }
    }

    private void complete(InitializationWriteScope scope, Command command, Execution execution, boolean failed) {
        var mapper = sessions.getMapper(TenantInitializationWriteMapper.class);
        String actor = Long.toString(scope.actorId());
        JsonNode stored = lockReceipt(mapper, scope, actor, command.key());
        if (stored == null) throw TenantInitializationOperation.unavailable();
        var receipt = requireSameRequest(stored, actor, command);
        if (receipt.status() != Status.UNKNOWN) return;
        var retry = command.retry() == null ? null : retryBaseline(mapper, scope, command.retry());
        var base = retry == null ? currentSelection(mapper, scope, command) : retry.selection();
        if (base == null || !stored.path("baseResultSeqs").equals(base.baseSeqs())) throw TenantInitializationOperation.conflict();
        if (!base.mode().equals(stored.path("executionMode").textValue())) throw TenantInitializationOperation.conflict();
        var requested = EnumSet.copyOf(command.effectiveSelection());
        if (retry != null && command.retry().component() == InitializationComponent.CARRY_FORWARD_RULES
            && retry.componentSource().path("auxiliaryTypesSelected").booleanValue()) {
            // 08只承接原操作明确选择的辅助维度前提，仍不重试辅助类型或独立映射组件。
            requested.add(InitializationComponent.AUXILIARY_TYPES);
        }
        scope.bindSelectedComponents(base.pending(), requested);

        ObjectNode complete = ((ObjectNode) stored).deepCopy().put("status", failed ? Status.FAILED.name() : Status.SUCCEEDED.name());
        if (!base.pending().isEmpty()) {
            if (failed && !receipt.operationId().equals(execution.operationId)) throw TenantInitializationOperation.conflict();
            var source = retry == null ? readOpeningPeriodSource(mapper, scope) : retry.bookSource();
            if (!source.equals(stored.path("openingPeriodSource"))) throw TenantInitializationOperation.conflict();
            if (retry != null) {
                if (!retry.original().operationId().equals(stored.path("originalOperationId").textValue())
                    || !retry.componentSource().equals(stored.path(TenantInitializationFailure.sourceField(command.retry().component())))) {
                    throw TenantInitializationOperation.conflict();
                }
            }
            if (!failed) beginComponentExecution(scope, receipt.operationId(), execution, command.action());
            publishComponents(mapper, scope, source, receipt.operationId(), base, complete, failed, execution, retry != null);
        }
        // 终态和组件同提交，排他锁后读到原待处理本身证明业务事务尚未提交该操作的组件。
        String path = "$.manualOperations.\"" + actor + "\".\"" + command.key() + "\"";
        if (sql(scope, () -> mapper.finishReceipt(scope, path, stored.toString(), complete.toString())) != 1
            || !complete.equals(lockReceipt(mapper, scope, actor, command.key()))) {
            throw TenantInitializationOperation.unavailable();
        }
        for (var result : complete.path("resultSeqs").properties()) {
            String code = InitializationComponent.valueOf(result.getKey()).name();
            String sequence = result.getValue().textValue();
            var ref = JSON.createObjectNode().put("actorId", actor).put("requestKey", command.key())
                .put("operationId", receipt.operationId()).put("resultSeq", sequence);
            String componentPath = "$.manualOperations._componentRefs." + code;
            if (sql(scope, () -> mapper.locateComponentReceipt(scope, componentPath, ref.toString(), path,
                receipt.operationId(), code, sequence)) != 1) throw TenantInitializationOperation.unavailable();
        }
        if (complete.path("initializationCompleted").booleanValue()) {
            try (var notice = routes.currentManualInitializationNotice(scope, receipt.operationId(), command.key())) {
                notices.persistTenantInitializationCompleted(notice, receipt.operationId(), scope.actorId());
            }
        }
        if (!failed && execution.audit != null) execution.audit.appendSuccess("{}", complete.path("componentResults").toString());
    }

    private void beginComponentExecution(InitializationWriteScope scope, String operationId, Execution execution, Action action) {
        execution.operationId = operationId;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                execution.rolledBack = status == STATUS_ROLLED_BACK;
            }
        });
        execution.audit = audits.begin(routes.currentManualInitializationAudit(scope), new ActionFacts(
            "01", action == Action.RETRY ? "重试初始化" : "补初始化", "企业初始化", operationId,
            action == Action.RETRY ? "重试当前已证失败组件" : "补齐本次选择的待初始化组件"));
    }

    private void publishComponents(TenantInitializationWriteMapper mapper, InitializationWriteScope scope,
        JsonNode source, String operationId, CurrentSelection base, ObjectNode complete, boolean failed, Execution execution,
        boolean retrying) {
        var period = InitializationComponent.ACCOUNTING_PERIODS;
        var periodVersion = "ACCOUNTING_PERIODS:" + digest(source);
        if (failed) {
            // 共享写者或提交状态不明时保留待核；有证回滚且定位到单项才追加失败结果。
            var code = execution.failedComponent;
            if (execution.failureAuditId <= 0 || code == null) throw TenantInitializationOperation.unavailable();
            var frozen = complete.path(TenantInitializationFailure.sourceField(code));
            if (!frozen.isObject()) throw TenantInitializationOperation.unavailable();
            publishComponentResult(mapper, scope, operationId, base, complete, code,
                TenantInitializationFailure.failureVersion(code, frozen), null,
                InitializationState.FAILED);
            complete.put("rollbackConfirmed", true).put("failureAuditId", Long.toString(execution.failureAuditId));
            return;
        }

        int fiscalYear = source.path("fiscalYear").intValue();
        var standard = AccountingStandard.valueOf(source.path("accountingStandard").textValue());
        var evidence = complete.putObject("componentResults");
        if (base.needsSubjects()) publishSubjects(mapper, scope, operationId, base, complete, evidence, fiscalYear, standard);
        if (base.needs(period)) {
            YearMonth start = YearMonth.parse(source.path("bookStartPeriod").textValue());
            execution.failedComponent = period;
            try (var periodScope = routes.currentManualOpeningPeriod(scope, start)) {
                var saved = periods.prepareForManualInitialization(periodScope, start);
                evidence.putObject(period.name()).put("periodId", saved.id())
                    .put("bookStartPeriod", start.toString()).put("status", saved.status());
                publishComponentResult(mapper, scope, operationId, base, complete, period, periodVersion, 1L,
                    InitializationState.SUCCEEDED);
            }
            execution.failedComponent = null;
        }
        if (base.needsReports()) publishReports(mapper, scope, operationId, base, complete, evidence, fiscalYear, standard, execution);
        if (base.needs(InitializationComponent.AUXILIARY_TYPES)) {
            var plan = readFrozen(complete, "auxiliarySource", AuxiliaryPresetVersionService.Version.class);
            var code = InitializationComponent.AUXILIARY_TYPES;
            execution.failedComponent = code;
            var copy = auxiliary.initializeForManual(scope, plan);
            publishComponentResult(mapper, scope, operationId, base, complete, code, code.name() + ":" + plan.version(),
                (long) copy.size(), InitializationState.SUCCEEDED);
            evidence.putObject(code.name()).put("presetVersion", plan.version())
                .put("typeCount", copy.size());
            execution.failedComponent = null;
        }
        for (var mapping : List.of(InitializationComponent.VOUCHER_SUBJECT_MAPPINGS, InitializationComponent.VOUCHER_AUXILIARY_MAPPINGS)) {
            if (base.needs(mapping)) {
                publishMappings(mapper, scope, source, operationId, base, complete, evidence, fiscalYear, standard, mapping, execution);
            }
        }
        if (base.needs(InitializationComponent.BUSINESS_VOUCHER_TEMPLATES)) {
            execution.failedComponent = InitializationComponent.BUSINESS_VOUCHER_TEMPLATES;
            publishBusinessVoucherTemplates(mapper, scope, source, operationId, base, complete, evidence, standard);
            execution.failedComponent = null;
        }
        if (base.needs(InitializationComponent.VOUCHER_RULES)) {
            publishVoucherRules(mapper, scope, source, operationId, base, complete, evidence, fiscalYear, standard, execution);
        }
        if (base.needs(InitializationComponent.ASSET_CATEGORIES)) {
            execution.failedComponent = InitializationComponent.ASSET_CATEGORIES;
            publishAssetCategories(mapper, scope, source, operationId, base, complete, evidence, fiscalYear, standard);
            execution.failedComponent = null;
        }
        if (base.needs(InitializationComponent.PRINT_TEMPLATES)) {
            var plan = readFrozen(complete, "printSource", PrintInitializationPlan.class);
            var code = InitializationComponent.PRINT_TEMPLATES;
            execution.failedComponent = code;
            var copies = printTemplates.initializeStandardCopies(routes.currentManualPrintInitialization(scope, plan));
            publishComponentResult(mapper, scope, operationId, base, complete, code, code.name() + ":" + plan.sha256(),
                (long) copies.size(), InitializationState.SUCCEEDED);
            var ids = evidence.putArray(code.name());
            for (var copy : copies) {
                ids.addObject().put("templateId", copy.templateId()).put("sourceVersionId", copy.sourceVersionId());
            }
            execution.failedComponent = null;
        }
        if (base.needs(InitializationComponent.CARRY_FORWARD_RULES)) {
            publishCarryForward(mapper, scope, source, operationId, base, complete, evidence, fiscalYear, standard, execution);
        }
        var facts = new TenantQuerySourceReader().decodeInitializationRows(sql(scope, () -> mapper.selectCurrentRows(scope)));
        // 单项重试可以先提交已修复的组件，只有全部基础组件就绪才发布完成事件。
        boolean initialized = Boolean.TRUE.equals(facts.initialized().value());
        if (!retrying && !initialized) throw TenantInitializationOperation.unavailable();
        if (initialized && !base.initializedBefore()) complete.put("initializationCompleted", true);
    }

    private SubjectOrigin readExistingSubjectOrigin(TenantInitializationWriteMapper mapper, InitializationWriteScope scope,
        int fiscalYear) {
        var facts = new TenantQuerySourceReader().decodeInitializationRows(sql(scope, () -> mapper.selectCurrentRows(scope)));
        var subject = InitializationComponent.ACCOUNTING_SUBJECTS;
        var annual = InitializationComponent.SUBJECT_YEAR_VERSION;
        var subjectFact = facts.components().get(subject);
        var annualFact = facts.components().get(annual);
        var subjectRef = facts.references().get(subject);
        var annualRef = facts.references().get(annual);
        if (subjectFact.state() != InitializationState.SUCCEEDED || annualFact.state() != InitializationState.SUCCEEDED
            || subjectRef == null || annualRef == null || !subjectRef.operationId().equals(annualRef.operationId())
            || !subjectFact.sourceVersion().equals(annualFact.sourceVersion())) throw TenantInitializationOperation.conflict();
        final String prefix = "ACCOUNTING_SUBJECTS:";
        String version = subjectFact.sourceVersion();
        if (!version.startsWith(prefix)) throw TenantInitializationOperation.conflict();
        var locator = sql(scope, () -> mapper.lockComponentFailureRef(scope, subject));
        if (locator.size() == 1 && locator.getFirst() != null) {
            var ref = TenantInitializationFailure.reference(TenantQuerySourceReader.readRoot(locator.getFirst()), subjectRef);
            if (ref == null) throw TenantInitializationOperation.conflict();
            var original = lockReceipt(mapper, scope, ref.actorId(), ref.requestKey());
            var receipt = TenantInitializationOperation.readReceipt(original, ref.actorId(), ref.requestKey(), Action.MANUAL);
            if (receipt == null || receipt.status() != Status.SUCCEEDED || !ref.operationId().equals(receipt.operationId())
                || !Long.valueOf(subjectRef.resultSeq()).equals(receipt.resultSeqs().get(subject))
                || !Long.valueOf(annualRef.resultSeq()).equals(receipt.resultSeqs().get(annual))) {
                throw TenantInitializationOperation.conflict();
            }
            var plan = readFrozen((ObjectNode) original, "subjectSource", SubjectInitializationPlan.class);
            var result = original.path("componentResults").path(subject.name());
            if (plan.year() != fiscalYear || !version.equals(prefix + plan.sourceRevision())
                || !plan.versionCode().equals(result.path("presetVersionCode").textValue())
                || result.path("fiscalYear").intValue() != fiscalYear) throw TenantInitializationOperation.conflict();
            return subjectOrigin(plan, result.path("tenantVersionCode").textValue());
        }
        if (locator.size() != 1 || subjectRef.resultSeq() != 1 || annualRef.resultSeq() != 1) {
            throw TenantInitializationOperation.conflict();
        }
        var creationRows = sql(scope, () -> mapper.selectCreationSubjectOrigin(scope));
        if (creationRows.size() != 1) throw TenantInitializationOperation.conflict();
        var original = TenantQuerySourceReader.readRoot(creationRows.getFirst());
        var source = original.path("subject");
        if (!subjectRef.operationId().equals(original.path("operationId").textValue())
            || !original.path("tenantId").isIntegralNumber() || original.path("tenantId").longValue() != scope.tenantId()
            || !source.isObject() || !source.equals(original.path("annual"))
            || !version.equals(source.path("source_version").textValue())
            || source.path("year").intValue() != fiscalYear) throw TenantInitializationOperation.conflict();
        return subjectOrigin(new SubjectInitializationPlan(fiscalYear, source.path("preset_version_code").textValue(),
            version.substring(prefix.length())), source.path("tenant_version_code").textValue());
    }

    private static SubjectOrigin subjectOrigin(SubjectInitializationPlan source, String enterpriseVersion) {
        if (enterpriseVersion == null || enterpriseVersion.isBlank()) throw TenantInitializationOperation.conflict();
        return new SubjectOrigin(source, enterpriseVersion);
    }

    private static String readExistingAuxiliaryVersion(TenantInitializationWriteMapper mapper, InitializationWriteScope scope) {
        String version = existingAuxiliaryVersion(mapper, scope);
        if (version == null) throw TenantInitializationOperation.conflict();
        return version;
    }

    private static String existingAuxiliaryVersion(TenantInitializationWriteMapper mapper, InitializationWriteScope scope) {
        var facts = new TenantQuerySourceReader().decodeInitializationRows(sql(scope, () -> mapper.selectCurrentRows(scope)));
        var result = facts.components().get(InitializationComponent.AUXILIARY_TYPES);
        if (result.state() != InitializationState.SUCCEEDED) return null;
        String source = result.sourceVersion();
        String prefix = "AUXILIARY_TYPES:";
        if (source == null || !source.startsWith(prefix)) {
            throw TenantInitializationOperation.conflict();
        }
        return source.substring(prefix.length());
    }

    private void publishMappings(TenantInitializationWriteMapper mapper, InitializationWriteScope scope, JsonNode bookSource,
        String operationId, CurrentSelection base, ObjectNode complete, ObjectNode evidence, int fiscalYear,
        AccountingStandard standard, InitializationComponent code, Execution execution) {
        boolean withAuxiliary = code == InitializationComponent.VOUCHER_AUXILIARY_MAPPINGS;
        String sourceField = TenantInitializationFailure.sourceField(code);
        var plan = readFrozen(complete, sourceField, SubjectMappingPlan.class);
        var source = mappingSubjectOrigin(mapper, scope, base, complete, evidence, fiscalYear);
        var rules = lockAccountingMembers(bookSource, standard, source, plan);
        String auxiliaryVersion = plan.platformAuxiliary().version();
        if (withAuxiliary && !auxiliaryVersion.equals(readExistingAuxiliaryVersion(mapper, scope))) {
            throw TenantInitializationOperation.conflict();
        }
        try (var subjectScope = routes.currentInitializationMappingSubjectRead(scope, fiscalYear, code);
             var mappingScope = routes.currentMappingInitialization(scope, code)) {
            var actual = subjects.readManualInitializationTree(subjectScope, fiscalYear);
            if (!source.enterpriseVersionCode().equals(actual.versionCode())) throw TenantInitializationOperation.conflict();
            // 原发布版、辅助类型与目标年度科目可核后才进入该组件的采用阶段。
            execution.failedComponent = code;
            var copies = accountingMappings.adoptManualMappings(mappingScope, source.source(), actual, rules, auxiliaryVersion);
            String version = (withAuxiliary ? "AUX_MAPPING_PRESET:" : "SUBJECT_MAPPING_PRESET:") + digest(complete.path(sourceField));
            evidence.putObject(code.name()).put("source_version", version).set("sources", JSON.valueToTree(copies));
            publishComponentResult(mapper, scope, operationId, base, complete, code, version,
                (long) copies.size(), InitializationState.SUCCEEDED);
        }
        execution.failedComponent = null;
    }

    private SubjectOrigin mappingSubjectOrigin(TenantInitializationWriteMapper mapper, InitializationWriteScope scope,
        CurrentSelection base, ObjectNode complete, JsonNode evidence, int fiscalYear) {
        return base.needsSubjects()
            ? subjectOrigin(readFrozen(complete, "subjectSource", SubjectInitializationPlan.class),
                evidence.path(InitializationComponent.ACCOUNTING_SUBJECTS.name()).path("tenantVersionCode").textValue())
            : readExistingSubjectOrigin(mapper, scope, fiscalYear);
    }

    private List<AccountingRulePresetSources.InitializationSource> lockAccountingMembers(JsonNode bookSource,
        AccountingStandard standard, SubjectOrigin source, SubjectMappingPlan plan) {
        if (!source.source().equals(plan.subjects().source()) || plan.subjects().enterpriseVersionCode() != null
            && !source.enterpriseVersionCode().equals(plan.subjects().enterpriseVersionCode())) throw TenantInitializationOperation.conflict();
        var members = selectedPresets(bookSource, standard).requireAccountingMembers();
        if (!members.equals(plan.rules().stream().map(AccountingRulePresetSources.InitializationSource::member).toList())) {
            throw TenantInitializationOperation.conflict();
        }
        var auxiliary = auxiliaryPresetVersions.readFrozenVersion(plan.platformAuxiliary().version());
        if (!plan.platformAuxiliary().equals(auxiliary)) throw TenantInitializationOperation.conflict();
        return plan.rules().stream().map(frozen -> {
            var locked = accountingRuleSources.lockExactForInitialization(frozen.member(), standard, source.source(), auxiliary,
                Long.parseLong(frozen.presetId()), Long.parseLong(frozen.versionNo()));
            if (!frozen.equals(locked)) throw TenantInitializationOperation.conflict();
            return locked;
        }).toList();
    }

    private static boolean requiresAuxiliaryMappings(List<AccountingRulePresetSources.InitializationSource> rules) {
        return rules.stream().flatMap(rule -> rule.mappings().stream())
            .anyMatch(mapping -> "AUX_MAPPING_PRESET".equals(mapping.recordType()));
    }

    private static void requireRuleDependencies(TenantInitializationWriteMapper mapper, InitializationWriteScope scope,
        CurrentSelection pending, List<AccountingRulePresetSources.InitializationSource> rules) {
        var required = EnumSet.of(InitializationComponent.VOUCHER_SUBJECT_MAPPINGS, InitializationComponent.BUSINESS_VOUCHER_TEMPLATES);
        if (requiresAuxiliaryMappings(rules)) {
            required.add(InitializationComponent.AUXILIARY_TYPES);
            required.add(InitializationComponent.VOUCHER_AUXILIARY_MAPPINGS);
        }
        var facts = new TenantQuerySourceReader().decodeInitializationRows(sql(scope, () -> mapper.selectCurrentRows(scope)));
        for (var component : required) {
            if ((pending == null || !pending.needs(component))
                && facts.components().get(component).state() != InitializationState.SUCCEEDED) {
                throw new BusinessException(1092, "补初始化会计规则缺少对应的企业映射、辅助维度或业务凭证模板", HttpStatus.CONFLICT);
            }
        }
    }

    private void publishVoucherRules(TenantInitializationWriteMapper mapper, InitializationWriteScope scope, JsonNode bookSource,
        String operationId, CurrentSelection base, ObjectNode complete, ObjectNode evidence, int fiscalYear, AccountingStandard standard,
        Execution execution) {
        var code = InitializationComponent.VOUCHER_RULES;
        var plan = readFrozen(complete, "voucherRuleSource", SubjectMappingPlan.class);
        var source = mappingSubjectOrigin(mapper, scope, base, complete, evidence, fiscalYear);
        var rules = lockAccountingMembers(bookSource, standard, source, plan);
        requireRuleDependencies(mapper, scope, null, rules);
        boolean auxiliary = requiresAuxiliaryMappings(rules);
        String auxiliaryVersion = plan.platformAuxiliary().version();
        if (auxiliary && !auxiliaryVersion.equals(readExistingAuxiliaryVersion(mapper, scope))) {
            throw TenantInitializationOperation.conflict();
        }
        try (var subjectScope = routes.currentInitializationMappingSubjectRead(scope, fiscalYear, code);
             var subjectMappings = routes.currentRuleInitializationMappings(scope, false);
             var templateScope = routes.currentRuleInitializationTemplates(scope);
             var ruleScope = routes.currentRuleInitialization(scope)) {
            var actual = subjects.readManualInitializationTree(subjectScope, fiscalYear);
            if (!source.enterpriseVersionCode().equals(actual.versionCode())) throw TenantInitializationOperation.conflict();
            var mappings = new ArrayList<>(accountingMappings.requireRuleMappings(subjectMappings, source.source(), actual, rules, auxiliaryVersion));
            if (auxiliary) {
                try (var auxiliaryScope = routes.currentRuleInitializationMappings(scope, true)) {
                    mappings.addAll(accountingMappings.requireRuleMappings(auxiliaryScope, source.source(), actual, rules, auxiliaryVersion));
                }
            }
            var templates = rules.stream().map(AccountingRulePresetSources.InitializationSource::voucherTemplate).distinct()
                .map(template -> formalVoucherTemplates.requireInitializationRuleTemplate(templateScope, template)).toList();
            execution.failedComponent = code;
            var copied = accountingRules.adoptManualRules(ruleScope, rules, fiscalYear, actual.versionCode(), operationId, mappings, templates);
            String version = "ACCOUNTING_RULE_PRESET:" + digest(complete.path("voucherRuleSource"));
            evidence.putObject(code.name()).put("source_version", version).set("sources", JSON.valueToTree(copied));
            publishComponentResult(mapper, scope, operationId, base, complete, code, version,
                (long) copied.size(), InitializationState.SUCCEEDED);
        }
        execution.failedComponent = null;
    }

    private static void requireBusinessVoucherSources(TenantInitializationPackages.PublishedPresetSelection selection,
        BusinessVoucherPlan plan) {
        var members = selection.businessVoucherPresets();
        if (members.isEmpty() || plan.sources().size() != members.size()
            || plan.sources().stream().map(FormalVoucherPresetService.Preset::presetId).distinct().count() != members.size()) {
            throw TenantInitializationOperation.unavailable();
        }
        for (int i = 0; i < members.size(); i++) members.get(i).requireSource(plan.sources().get(i));
    }

    private void publishBusinessVoucherTemplates(TenantInitializationWriteMapper mapper, InitializationWriteScope scope,
        JsonNode source, String operationId, CurrentSelection base, ObjectNode complete, ObjectNode evidence,
        AccountingStandard standard) {
        var code = InitializationComponent.BUSINESS_VOUCHER_TEMPLATES;
        var plan = readFrozen(complete, "businessVoucherSource", BusinessVoucherPlan.class);
        requireBusinessVoucherSources(selectedPresets(source, standard), plan);
        try (var templateScope = routes.currentInitializationVoucherTemplates(scope)) {
            var requiredTypes = plan.sources().stream().map(item -> item.definition().voucherTypeCode()).collect(Collectors.toSet());
            boolean typesCreated = voucherTypes.ensureForTemplateInitialization(routes, templateScope, requiredTypes);
            var copies = formalVoucherTemplates.adoptForInitialization(templateScope, plan.sources(), operationId);
            String version = "VOUCHER_MAPPING_PRESET:" + digest(complete.path("businessVoucherSource"));
            var result = evidence.putObject(code.name()).put("builtInVoucherTypesCreated", typesCreated).put("source_version", version);
            result.set("templates", JSON.valueToTree(copies));
            var sources = result.putArray("sources");
            for (var preset : plan.sources()) {
                sources.addObject().put("template_code", preset.templateCode()).put("version_code", preset.versionCode());
            }
            publishComponentResult(mapper, scope, operationId, base, complete, code, version,
                (long) copies.size(), InitializationState.SUCCEEDED);
        }
    }

    private void publishAssetCategories(TenantInitializationWriteMapper mapper, InitializationWriteScope scope, JsonNode bookSource,
        String operationId, CurrentSelection base, ObjectNode complete, ObjectNode evidence, int year,
        AccountingStandard standard) {
        var frozen = readFrozen(complete, "assetSource", AssetCategoryPresetService.Preset.class);
        if (!selectedPresets(bookSource, standard).assetCategoryPreset().equals(frozen.templateCode())) {
            throw TenantInitializationOperation.conflict();
        }
        var actual = assetCategories.applyManualInitializationPreset(scope, year, frozen);
        var code = InitializationComponent.ASSET_CATEGORIES;
        var source = TenantCreationPublishedPresets.assetCategoryPreset(frozen);
        publishComponentResult(mapper, scope, operationId, base, complete, code, source.sourceVersion(code.name()),
            (long) actual.categoryIds().size(), InitializationState.SUCCEEDED);
        evidence.set(code.name(), JSON.valueToTree(source.result(code.name(), actual.categoryIds())));
    }

    private void publishCarryForward(TenantInitializationWriteMapper mapper, InitializationWriteScope scope, JsonNode bookSource,
        String operationId, CurrentSelection base, ObjectNode complete, ObjectNode evidence, int year, AccountingStandard standard,
        Execution execution) {
        var plan = readFrozen(complete, "carryForwardSource", CarryForwardPlan.class);
        var codes = selectedPresets(bookSource, standard).carryForwardPresets();
        if (plan.method() != readCarryForwardMethod(mapper, scope)
            || !codes.equals(plan.sources().stream().map(TenantCreationPublishedPresets.Preset::templateCode).toList())) {
            throw TenantInitializationOperation.conflict();
        }
        var locked = new java.util.ArrayList<CarryForwardPresetService.AdoptionSource>(plan.sources().size());
        for (var frozen : plan.sources()) {
            var source = carryForward.lockManualInitializationSource(scope, frozen.presetKey(), frozen.versionNumber(), frozen.revisionNumber());
            if (!frozen.equals(TenantCreationPublishedPresets.carryForwardPreset(source))) {
                throw TenantInitializationOperation.conflict();
            }
            locked.add(source);
        }
        var code = InitializationComponent.CARRY_FORWARD_RULES;
        execution.failedComponent = code;
        var copies = carryForward.applyManualInitialization(scope, operationId, year, standard, locked);
        if (copies.size() != plan.sources().size()) throw TenantInitializationOperation.unavailable();
        String version = TenantCreationPublishedPresets.carryForwardSourceVersion(plan.sources());
        var actual = evidence.putObject(code.name()).put("source_version", version);
        actual.set("sources", JSON.valueToTree(plan.sources()));
        var references = actual.putArray("copies");
        for (int index = 0; index < copies.size(); index++) {
            var copy = copies.get(index);
            var expected = plan.sources().get(index);
            if (copy.accountingRuleId() <= 0 || copy.accountingRuleVersionId() <= 0
                || !expected.presetId().equals(copy.sourceSnapshot().path("presetId").textValue())
                || !expected.versionNo().equals(copy.sourceSnapshot().path("sourceVersionNo").textValue())
                || !expected.sourceRevision().equals(copy.sourceSnapshot().path("sourceRevision").textValue())) {
                throw TenantInitializationOperation.unavailable();
            }
            references.addObject().put("rule_code", copy.ruleCode()).put("rule_id", Long.toString(copy.accountingRuleId()))
                .put("rule_version_id", Long.toString(copy.accountingRuleVersionId()));
        }
        publishComponentResult(mapper, scope, operationId, base, complete, code, version,
            (long) copies.size(), InitializationState.SUCCEEDED);
        execution.failedComponent = null;
    }

    private void publishSubjects(TenantInitializationWriteMapper mapper, InitializationWriteScope scope, String operationId,
        CurrentSelection base, ObjectNode complete, ObjectNode evidence, int fiscalYear, AccountingStandard standard) {
        var plan = readFrozen(complete, "subjectSource", SubjectInitializationPlan.class);
        try (var subjectScope = routes.currentManualSubjectInitialization(scope, fiscalYear)) {
            // 两条结果来自同一棵真实科目树及其启用年度关系，使用同一个公共来源摘要。
            if (!AccountingSubjectService.initializationPresetCode(standard, fiscalYear, null).equals(plan.versionCode())) {
                throw TenantInitializationOperation.conflict();
            }
            var copy = subjects.initializeTenantForManual(subjectScope, plan);
            var subject = InitializationComponent.ACCOUNTING_SUBJECTS;
            var year = InitializationComponent.SUBJECT_YEAR_VERSION;
            String version = subject.name() + ":" + plan.sourceRevision();
            publishComponentResult(mapper, scope, operationId, base, complete, subject, version,
                (long) copy.subjects().size(), InitializationState.SUCCEEDED);
            publishComponentResult(mapper, scope, operationId, base, complete, year, version, 1L,
                InitializationState.SUCCEEDED);
            evidence.putObject(subject.name()).put("presetVersionCode", plan.versionCode())
                .put("fiscalYear", fiscalYear).put("tenantVersionCode", copy.versionCode())
                .put("subjectCount", copy.subjects().size());
        }
    }

    private void publishReports(TenantInitializationWriteMapper mapper, InitializationWriteScope scope, String operationId,
        CurrentSelection base, ObjectNode complete, ObjectNode evidence, int fiscalYear, AccountingStandard standard,
        Execution execution) {
        var plan = readFrozen(complete, "reportSource", ReportInitializationPlan.class);
        var templates = InitializationComponent.REPORT_TEMPLATES;
        var rules = InitializationComponent.REPORT_GENERATION_RULES;
        // 报表模板是生成规则的前提。两阶段共用事务，但失败时只登记实际失败的阶段。
        for (var code : List.of(templates, rules)) {
            if (!base.needs(code)) continue;
            try (var subjectScope = routes.currentInitializationReportSubjectRead(scope, fiscalYear, code);
                 var reportScope = routes.currentManualReportInitialization(scope, code)) {
                var tree = subjects.readManualInitializationTree(subjectScope, fiscalYear);
                execution.failedComponent = code;
                var copies = reports.applyManualInitializationPlan(reportScope, standard, plan, fiscalYear, tree,
                    code == templates, code == rules);
                publishComponentResult(mapper, scope, operationId, base, complete, code, code.name() + ":" + plan.sha256(),
                    (long) copies.size(), InitializationState.SUCCEEDED);
                evidence.set(code.name(), JSON.valueToTree(copies));
            }
            execution.failedComponent = null;
        }
    }

    private static <T> T readFrozen(ObjectNode receipt, String field, Class<T> type) {
        var source = receipt.path(field);
        if (!source.isObject()) throw TenantInitializationOperation.unavailable();
        try {
            return JSON.treeToValue(source, type);
        } catch (IOException malformed) {
            throw TenantInitializationOperation.unavailable();
        }
    }

    private static void publishComponentResult(TenantInitializationWriteMapper mapper, InitializationWriteScope scope,
        String operationId, CurrentSelection base, ObjectNode complete, InitializationComponent code, String version,
        Long count, InitializationState state) {
        if (!base.needs(code)) throw TenantInitializationOperation.unavailable();
        long nextSeq = base.nextSeq(code);
        String failure = state == InitializationState.FAILED ? TenantQueryModels.InitializationFailure.INIT_FAILED.name() : null;
        LocalDateTime time = LocalDateTime.now(ZoneId.of("Asia/Shanghai")).withNano(0);
        if (sql(scope, () -> mapper.insertComponentResult(scope, operationId, code.name(), nextSeq, version, state.name(),
            count, failure, time)) != 1) throw TenantInitializationOperation.unavailable();

        var facts = new TenantQuerySourceReader().decodeInitializationRows(sql(scope, () -> mapper.selectCurrentRows(scope)));
        var reference = facts.references().get(code);
        var result = facts.components().get(code);
        if (reference == null || !operationId.equals(reference.operationId()) || reference.resultSeq() != nextSeq
            || state != result.state() || !version.equals(result.sourceVersion())
            || (count != null && !count.toString().equals(result.objectCount()))) {
            throw TenantInitializationOperation.unavailable();
        }
        ((ObjectNode) complete.path("resultSeqs")).put(code.name(), Long.toString(nextSeq));
    }

    private static TenantInitializationOperation.Receipt requireSameRequest(JsonNode stored, String actor, Command command) {
        var storedAction = stored.path("action").textValue();
        if (!command.action().name().equals(storedAction)) throw TenantInitializationOperation.conflict();
        var receipt = TenantInitializationOperation.readReceipt(stored, actor, command.key(), command.action());
        if (receipt == null) throw TenantInitializationOperation.unavailable();
        if (command.retry() == null) {
            if (!stored.path("selectedComponents").isArray()) throw TenantInitializationOperation.unavailable();
            if (!command.normalizedSelection().equals(stored.path("selectedComponents"))) throw TenantInitializationOperation.conflict();
        } else if (!command.retry().component().name().equals(stored.path("componentCode").textValue())
            || !Long.toString(command.retry().expectedResultSeq()).equals(stored.path("expectedResultSeq").textValue())) {
            throw TenantInitializationOperation.conflict();
        }
        return receipt;
    }

    private static RetryBaseline retryBaseline(TenantInitializationWriteMapper mapper, InitializationWriteScope scope, Retry retry) {
        var facts = new TenantQuerySourceReader().decodeInitializationRows(sql(scope, () -> mapper.selectCurrentRows(scope)));
        var component = facts.components().get(retry.component());
        var current = facts.references().get(retry.component());
        if (current == null) throw TenantInitializationOperation.unavailable();
        if (retry.expectedResultSeq() != current.resultSeq() || current.resultSeq() == Long.MAX_VALUE
            || component.state() != InitializationState.FAILED) throw TenantInitializationOperation.conflict();
        if (TenantInitializationFailure.sourceField(retry.component()) == null) throw TenantInitializationOperation.unavailable();
        var original = findRecordedFailure(mapper, scope, retry.component(), current, component.sourceVersion());
        if (original == null) throw TenantInitializationOperation.unavailable();
        var prerequisites = TenantInitializationFailure.prerequisites(retry.component(), facts.components(), original.componentSource());
        if (prerequisites == TenantInitializationFailure.Prerequisites.UNKNOWN) throw TenantInitializationOperation.unavailable();
        if (prerequisites == TenantInitializationFailure.Prerequisites.BLOCKED) throw TenantInitializationOperation.conflict();
        // 重试核原失败账套和冻结版本，从不重新选取公共发布版。
        if (!original.bookSource().equals(readOpeningPeriodSource(mapper, scope))) throw TenantInitializationOperation.conflict();
        var base = JSON.createObjectNode().put(retry.component().name(), Long.toString(current.resultSeq()));
        return new RetryBaseline(original.original(), original.bookSource(), original.componentSource(),
            new CurrentSelection(base, EnumSet.of(retry.component()), Boolean.TRUE.equals(facts.initialized().value())));
    }

    private static RecordedFailure findRecordedFailure(TenantInitializationWriteMapper mapper, InitializationWriteScope scope,
        InitializationComponent code, TenantQueryModels.ComponentReference current, String sourceVersion) {
        // 只按当前组件事实反查服务端索引，原操作详细内容不进入新主体的响应。
        var rows = sql(scope, () -> mapper.lockComponentFailureRef(scope, code));
        if (rows == null || rows.size() != 1 || rows.getFirst() == null) return null;
        final TenantInitializationFailure.Reference original;
        try {
            original = TenantInitializationFailure.reference(JSON.readTree(rows.getFirst()), current);
        } catch (IOException malformed) {
            return null;
        }
        if (original == null) return null;
        var receipt = lockReceipt(mapper, scope, original.actorId(), original.requestKey());
        var source = TenantInitializationFailure.componentSource(code, original, receipt, sourceVersion);
        return source == null ? null : new RecordedFailure(original, receipt.path("openingPeriodSource"), source);
    }

    private static CurrentSelection currentSelection(TenantInitializationWriteMapper mapper, InitializationWriteScope scope, Command command) {
        var facts = new TenantQuerySourceReader().decodeInitializationRows(sql(scope, () -> mapper.selectCurrentRows(scope)));
        var base = JSON.createObjectNode();
        var pending = EnumSet.noneOf(InitializationComponent.class);
        for (var code : command.effectiveSelection()) {
            var reference = facts.references().get(code);
            var fact = facts.components().get(code);
            var state = fact.state();
            if (reference == null) return null;
            if (state != InitializationState.SUCCEEDED) {
                boolean hasWriter = REQUIRED_SELECTION.contains(code) || code == InitializationComponent.SUBJECT_YEAR_VERSION
                    || TenantInitializationFailure.sourceField(code) != null;
                // 新主动补初始化可同时准备未就绪的依赖和有证失败项，仍在一笔事务提交。
                boolean canWrite = state == InitializationState.NOT_STARTED
                    || state == InitializationState.FAILED && TenantInitializationFailure.sourceField(code) != null
                        && findRecordedFailure(mapper, scope, code, reference, fact.sourceVersion()) != null;
                if (!hasWriter || !canWrite || reference.resultSeq() == Long.MAX_VALUE) return null;
                pending.add(code);
            }
            base.put(code.name(), Long.toString(reference.resultSeq()));
        }
        for (var code : List.of(InitializationComponent.ADMIN_USER, InitializationComponent.PRESET_ROLES,
            InitializationComponent.SETTLEMENT_METHODS)) {
            var component = facts.components().get(code);
            if (component.state() != InitializationState.SUCCEEDED) return null;
            base.put(code.name(), Long.toString(facts.references().get(code).resultSeq()));
        }
        // 第一次复制科目会同时创建年度关系。仅有一边成功时，须先核对原有分支，不重复生成或补造另一条结果。
        if (pending.contains(InitializationComponent.ACCOUNTING_SUBJECTS)
            != pending.contains(InitializationComponent.SUBJECT_YEAR_VERSION)) return null;
        return new CurrentSelection(base, pending, Boolean.TRUE.equals(facts.initialized().value()));
    }

    private static JsonNode readOpeningPeriodSource(TenantInitializationWriteMapper mapper, InitializationWriteScope scope) {
        var rows = sql(scope, () -> mapper.selectOpeningPeriodSource(scope));
        if (rows == null || rows.size() != 1 || rows.getFirst() == null) throw TenantInitializationOperation.unavailable();
        try {
            var source = JSON.readTree(rows.getFirst());
            if (source == null || !source.isObject()) throw TenantInitializationOperation.unavailable();
            String standard = source.path("accountingStandard").textValue();
            String packageId = source.path("packageId").textValue();
            String month = source.path("bookStartPeriod").textValue();
            var fiscalYear = source.path("fiscalYear");
            String migrationMode = source.path("migrationMode").textValue();
            if (!("small".equals(standard) && "INIT-SMALL".equals(packageId)
                    || "enterprise".equals(standard) && "INIT-GENERAL".equals(packageId))
                || month == null || !month.matches("[1-9][0-9]{3}-(0[1-9]|1[0-2])")
                || !fiscalYear.isIntegralNumber() || !fiscalYear.canConvertToInt()
                || fiscalYear.intValue() < 1 || fiscalYear.intValue() > 9999
                || !("BALANCE_MIGRATION".equals(migrationMode) || "FULL_HISTORY".equals(migrationMode))) {
                throw TenantInitializationOperation.unavailable();
            }
            return source;
        } catch (IOException malformed) {
            throw TenantInitializationOperation.unavailable();
        }
    }

    static String digest(JsonNode source) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(source.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("缺少SHA-256", missing);
        }
    }

    private static JsonNode lockReceipt(TenantInitializationWriteMapper mapper, InitializationWriteScope scope, String actor, String key) {
        return TenantInitializationOperation.readStoredReceipt(sql(scope, () -> mapper.lockReceipt(scope, actor, key)));
    }

    private <T> T withWrite(String tenantCode, Action action, Function<InitializationWriteScope, T> operation) {
        writeLock.requireExclusiveLifecycleAvailable(tenantCode);
        var route = routes.currentExclusiveWrite();
        if (!tenantCode.equals(route.getTenantCode())) throw forbidden();
        writeLock.lockExclusiveLifecycle(tenantCode);
        route.requireMapperSession(sessions);
        try (var scope = routes.currentInitializationWrite(route, action)) {
            T result = operation.apply(scope);
            scope.revalidate();
            return result;
        }
    }

    private static <T> T sql(InitializationWriteScope scope, Supplier<T> query) {
        scope.beforeSql();
        T result = query.get();
        scope.afterSql();
        return result;
    }

    private static Command parse(byte[] request) {
        try {
            JsonNode input = JSON.readTree(request);
            if (input == null || !input.isObject() || input.size() != 2 || !input.path("selectedComponents").isArray()) {
                throw TenantInitializationOperation.invalidInput();
            }
            String key = TenantInitializationOperation.requireRequestKey(input.path("requestKey").textValue());
            var selection = EnumSet.noneOf(InitializationComponent.class);
            for (var value : input.path("selectedComponents")) {
                if (!value.isTextual()) throw TenantInitializationOperation.invalidInput();
                var component = InitializationComponent.valueOf(value.textValue());
                if (component == InitializationComponent.ADMIN_USER || component == InitializationComponent.PRESET_ROLES
                    || component == InitializationComponent.SETTLEMENT_METHODS || component == InitializationComponent.SUBJECT_YEAR_VERSION
                    || !selection.add(component)) throw TenantInitializationOperation.invalidInput();
            }
            if (!selection.containsAll(REQUIRED_SELECTION)) throw TenantInitializationOperation.invalidInput();
            var normalized = JSON.valueToTree(selection.stream().map(Enum::name).toList());
            selection.add(InitializationComponent.SUBJECT_YEAR_VERSION);
            if (!selection.contains(InitializationComponent.AUXILIARY_TYPES)) {
                selection.remove(InitializationComponent.VOUCHER_AUXILIARY_MAPPINGS);
            }
            return new Command(key, normalized, selection, null);
        } catch (IOException | IllegalArgumentException invalid) {
            throw TenantInitializationOperation.invalidInput();
        }
    }

    private static Command parseRetry(byte[] request) {
        try {
            JsonNode input = JSON.readTree(request);
            if (input == null || !input.isObject() || input.size() != 3
                || !input.path("componentCode").isTextual()) throw TenantInitializationOperation.invalidInput();
            String key = TenantInitializationOperation.requireRequestKey(input.path("requestKey").textValue());
            var component = InitializationComponent.valueOf(input.path("componentCode").textValue());
            if (component == InitializationComponent.ADMIN_USER || component == InitializationComponent.PRESET_ROLES
                || component == InitializationComponent.SETTLEMENT_METHODS) throw TenantInitializationOperation.invalidInput();
            String sequence = input.path("expectedResultSeq").textValue();
            if (sequence == null || !sequence.matches("[1-9][0-9]{0,18}")) throw TenantInitializationOperation.invalidInput();
            var retry = new Retry(component, Long.parseLong(sequence));
            return new Command(key, null, EnumSet.of(component), retry);
        } catch (IOException | IllegalArgumentException invalid) {
            throw TenantInitializationOperation.invalidInput();
        }
    }

    private static void requireCurrentHome(String tenantCode) {
        try { TenantCodeValidator.requireValid(tenantCode); }
        catch (IllegalArgumentException invalid) { throw TenantInitializationOperation.invalidInput(); }
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
            || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal)) {
            throw new BusinessException(2007, "未登录", HttpStatus.UNAUTHORIZED);
        }
        if (principal.isCrossTenant() || "system".equalsIgnoreCase(tenantCode)
            || !tenantCode.equals(principal.homeTenantCode()) || !tenantCode.equals(principal.tenantCode())) throw forbidden();
    }

    private static BusinessException forbidden() {
        return new BusinessException(3001, "无本企补初始化权限", HttpStatus.FORBIDDEN);
    }
}
