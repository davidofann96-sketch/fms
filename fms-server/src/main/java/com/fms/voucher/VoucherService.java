package com.fms.voucher;

import com.fms.audit.AuditEvent;
import com.fms.audit.AuditService;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.importing.BusinessImportBatchStore;
import com.fms.importing.BusinessImportBatchStore.Status;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.audit.TenantExternalVoucherAuditWriter;
import com.fms.audit.TenantVoucherAuditWriter;
import com.fms.audit.TenantSystemTaskAuditWriter;
import com.fms.auth.AuthUserRepository;
import com.fms.auth.CurrentTenantEffectivePermissionsReader.ActionGrant;
import com.fms.auth.FieldAccessLevel;
import com.fms.auth.RoleFieldPermissionPolicy;
import com.fms.businessvoucher.BusinessVoucherLinkService;
import com.fms.businessvoucher.BusinessVoucherLinkService.VoucherLinkStatusChange;
import com.fms.businessvoucher.VoucherTemplateChangeLog.SourcePreset;
import com.fms.external.ExternalDocumentManualChangeService;
import com.fms.external.ExternalDocumentCommandService.VoucherReadTarget;
import com.fms.external.ExternalDocumentCommandService.VoucherWriteTarget;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.voucher.VoucherEntryTemplateSnapshotMapper.SourceEvidence;
import com.fms.external.ExternalVoucherPostingGuard;
import com.fms.auxiliary.AuxiliaryService;
import com.fms.auxiliary.AuxiliarySupplementEditorState;
import com.fms.auxiliary.AuxiliaryRepository;
import com.fms.auxiliary.AuxiliaryRuleRecord;
import com.fms.auxiliary.AuxiliaryTypeRecord;
import com.fms.auxiliary.AuxiliaryValueRecord;
import com.fms.common.exception.BusinessException;
import com.fms.common.file.CsvRecords;
import com.fms.notice.NoticeService;
import com.fms.notice.NoticeType;
import com.fms.period.AccountingPeriodService;
import com.fms.report.CashFlowItemCatalog;
import com.fms.report.CashFlowItemOptionResponse;
import com.fms.security.JwtUserPrincipal;
import com.fms.security.PermissionService;
import com.fms.subject.AccountingSubjectRepository;
import com.fms.subject.AccountingSubjectResponse;
import com.fms.subject.AccountingSubjectService;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.PlatformCreationArchivePrefetcher;
import com.fms.tenant.AuditHistoryArchiveReader;
import com.fms.tenant.PlatformCreationArchivePrefetcher.ArchiveSnapshotChanged;
import com.fms.tenant.PlatformCreationArchivePrefetcher.HomeVoucherArchive;
import com.fms.tenant.TenantTableRouteService.BusinessWriteRoute;
import com.fms.tenant.TenantTableRouteService.CrossTenantVoucherReadScope;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessAction;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessWriteScope;
import com.fms.tenant.TenantTableRouteService.ExternalAccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.ExternalDocumentVoucherReadScope;
import com.fms.tenant.TenantTableRouteService.ExternalVoucherWriteScope;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.PrintUseScope;
import com.fms.tenant.TenantTableRouteService.ReportReadScope;
import com.fms.tenant.TenantTableRouteService.ReportWriteScope;
import com.fms.tenant.TenantTableRouteService.ScheduledTaskScope;
import com.fms.tenant.TenantTableRouteService.TrustedBusinessYearContext;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessAction;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import com.fms.tenant.TenantService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class VoucherService {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(VoucherService.class);
    private final VoucherRepository voucherRepository;
    private final AccountingPeriodService periodService;
    private final AccountingSubjectService subjectService;
    private final AccountingSubjectRepository subjectRepository;
    private final AuxiliaryRepository auxiliaryRepository;
    private final PermissionService permissionService;
    private final AuditService auditService;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final TenantService tenantService;
    private final BusinessVoucherLinkService businessVoucherLinkService;
    private final CashFlowItemCatalog cashFlowItemCatalog;
    private final AuthUserRepository authUserRepository;
    private final NoticeService noticeService;
    private final ExternalDocumentManualChangeService externalDocumentManualChangeService;
    private final ExternalVoucherPostingGuard externalVoucherPostingGuard;
    private TenantTableRouteService tenantTableRouteService;
    private TenantSystemTaskAuditWriter systemTaskAuditWriter;
    private BusinessImportBatchStore voucherImportBatches;
    private VoucherAttachmentService voucherAttachments;
    private TransactionTemplate voucherItemTransaction;
    private TransactionTemplate voucherHistoryTransaction;
    private AuditHistoryArchiveReader voucherHistoryArchives;
    private VoucherOperationHistoryMapper voucherOperationHistory;
    private com.fms.auth.PrimaryTransactionContexts voucherTransactions;
    private PlatformCreationArchivePrefetcher voucherArchivePrefetcher;
    private VoucherSourceTraceProvider voucherSourceTraceProvider;
    private VoucherCoreMapper voucherCoreMapper;
    private VoucherEntryTemplateVersionMapper entryTemplateVersions;
    private VoucherEntryTemplateSnapshotMapper entryTemplateSnapshots;
    private TenantExternalVoucherAuditWriter externalVoucherAuditWriter;
    private TenantVoucherAuditWriter voucherAuditWriter;
    private TenantBusinessAuditWriter voucherConfigurationAuditWriter;
    private com.fms.auth.CurrentTenantFieldPermissionReader voucherFieldPermissions;
    private ObjectMapper responseJson;
    private SqlSessionTemplate voucherSessions;
    private static final ObjectMapper AUDIT_JSON = new ObjectMapper();
    private static final String INITIAL_ENTRY_TEMPLATE_VERSION = "1";
    private static final BigDecimal MAX_DRAFT_ENTRY_AMOUNT = new BigDecimal("999999999999.999999");
    private static final java.time.ZoneId BUSINESS_ZONE = java.time.ZoneId.of("Asia/Shanghai");
    private static final String ENTRY_TEMPLATE_CREATED_SOURCE = "voucher.entry-template-created.v1";
    private static final String ENTRY_TEMPLATE_EDITED_SOURCE = "voucher.entry-template-edited.v1";
    private static final String ENTRY_TEMPLATE_ARCHIVED_SOURCE = "voucher.entry-template-archived.v1";
    private AuxiliaryService auxiliaryService;
    private VoucherAuxiliaryValidator voucherAuxiliaries;

    public VoucherService(
        VoucherRepository voucherRepository,
        AccountingPeriodService periodService,
        AccountingSubjectService subjectService,
        AccountingSubjectRepository subjectRepository,
        AuxiliaryRepository auxiliaryRepository,
        PermissionService permissionService,
        AuditService auditService,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantService tenantService,
        BusinessVoucherLinkService businessVoucherLinkService,
        CashFlowItemCatalog cashFlowItemCatalog,
        AuthUserRepository authUserRepository,
        NoticeService noticeService,
        ExternalDocumentManualChangeService externalDocumentManualChangeService,
        ExternalVoucherPostingGuard externalVoucherPostingGuard
    ) {
        this.voucherRepository = voucherRepository;
        this.periodService = periodService;
        this.subjectService = subjectService;
        this.subjectRepository = subjectRepository;
        this.auxiliaryRepository = auxiliaryRepository;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.tenantService = tenantService;
        this.businessVoucherLinkService = businessVoucherLinkService;
        this.cashFlowItemCatalog = cashFlowItemCatalog;
        this.authUserRepository = authUserRepository;
        this.noticeService = noticeService;
        this.externalDocumentManualChangeService = externalDocumentManualChangeService;
        this.externalVoucherPostingGuard = externalVoucherPostingGuard;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<CashFlowItemOptionResponse> cashFlowItems(String tenantCode) {
        ensureCurrentTenant(tenantCode);
        if (tenantTableRouteService == null) {
            return cashFlowItemCatalog.items(tenantCode);
        }
        try (VoucherBusinessScope scope = tenantTableRouteService.currentVoucherBusiness(
            tenantCode, VoucherBusinessAction.VOUCHER_VIEW)) {
            return cashFlowItemCatalog.items(scope);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<VoucherResponse> list(String tenantCode, int year, Integer month) {
        if (tenantTableRouteService == null) {
            ensureCurrentTenant(tenantCode);
            return vouchersForRange(tenantCode, year, month).stream()
                .filter(record -> !isCrossTenantReviewSession() || "待复核".equals(record.status()))
                .map(this::responseWithSourceTrace)
                .toList();
        }
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        if (principal != null && principal.isCrossTenant()) {
            throw new IllegalStateException("跨企凭证读取须经原授权和同事务审计入口");
        }
        ensureCurrentTenant(tenantCode);
        try (VoucherBusinessScope scope = tenantTableRouteService.currentVoucherBusiness(
            tenantCode, VoucherBusinessAction.VOUCHER_VIEW)) {
            return fixedTableResponses(scope, voucherCoreMapper.findVoucherRows(scope, year, month)).stream()
                .filter(response -> !isCrossTenantReviewSession() || "待复核".equals(response.status()))
                .map(response -> responseWithSourceTrace(tenantCode, response.voucherId(), response))
                .toList();
        }
    }

    private static final Set<String> VIEW_HEADER_FIELDS = Set.of("year", "month", "versionCode", "voucherType",
        "businessNo", "voucherTypeId", "sequenceNo", "internalNo", "formalNo", "voucherDate", "summary", "source", "sourceNo", "sourceVersion",
        "sourceRequestId", "sourceDocumentType", "status", "createdBy", "createdAt", "reviewedBy", "reviewedAt", "postedBy",
        "postedAt", "submissionVersion", "totalDebit", "totalCredit", "attachmentCount");
    private static final Set<String> VIEW_ENTRY_FIELDS = VoucherAuditFieldCatalog.fields(VoucherAuditFieldCatalog.ENTRY);

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<ObjectNode> listVisible(String tenantCode, int year, Integer month) {
        if (!VoucherPeriodInput.isYear(year) || month != null && !VoucherPeriodInput.isMonth(month)) {
            throw new BusinessException(2400, "凭证筛选年月无效", HttpStatus.BAD_REQUEST);
        }
        if (tenantTableRouteService == null || voucherCoreMapper == null) throw new IllegalStateException("凭证固定读取未装配");
        ensureCurrentTenant(tenantCode);
        try (VoucherBusinessScope scope = tenantTableRouteService.currentVoucherBusiness(
            tenantCode, VoucherBusinessAction.VOUCHER_VIEW)) {
            ViewFacts facts = currentViewFacts(scope);
            List<VoucherCoreRow.Voucher> rows = voucherCoreMapper.findVoucherRows(scope, year, month);
            List<VoucherCoreRow.Voucher> selected = new ArrayList<>();
            for (var row : rows) if (!viewRoles(facts, row.creatorUserId).isEmpty()) selected.add(row);
            List<VoucherResponse> responses = fixedTableResponses(scope, selected);
            List<ObjectNode> result = new ArrayList<>();
            for (int i = 0; i < selected.size(); i++) {
                var row = selected.get(i);
                VoucherResponse response = responseWithSourceTrace(tenantCode, row.voucherId, responses.get(i));
                result.add(projectView(facts, row, response));
            }
            scope.requireViewFieldSession(voucherSessions);
            return List.copyOf(result);
        }
    }

    public record VisibleVoucherPage(List<ObjectNode> records, long total, int page, int pageSize,
        Map<String, Long> statusTotals, List<String> sources, List<String> types) { }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VisibleVoucherPage pageVisible(String tenantCode, VoucherListQuery filters) {
        if (tenantTableRouteService == null || voucherCoreMapper == null) throw new IllegalStateException("凭证固定读取未装配");
        filters.requireValid();
        ensureCurrentTenant(tenantCode);
        try (VoucherBusinessScope scope = tenantTableRouteService.currentVoucherBusiness(
            tenantCode, VoucherBusinessAction.VOUCHER_VIEW)) {
            ViewFacts facts = currentViewFacts(scope);
            if (viewRoles(facts, facts.principal().userId()).isEmpty()) {
                throw new IllegalStateException("凭证读取动作角色事实不可核");
            }
            Long ownerId = facts.header().grant().grantingRoles().stream()
                .anyMatch(role -> role.dataScope() == com.fms.role.DataScope.ALL) ? null : facts.principal().userId();
            var facets = voucherCoreMapper.findVoucherListFacets(scope, filters, ownerId);
            Map<String, Long> statusTotals = new LinkedHashMap<>();
            Set<String> sources = new java.util.TreeSet<>();
            Set<String> types = new java.util.TreeSet<>();
            for (var facet : facets) {
                statusTotals.merge(facet.status(), facet.count(), Math::addExact);
                if (facet.source() != null && !facet.source().isBlank()) sources.add(facet.source());
                if (facet.voucherType() != null && !facet.voucherType().isBlank()) types.add(facet.voucherType());
            }
            long total = voucherCoreMapper.countVoucherList(scope, filters, ownerId);
            var rows = voucherCoreMapper.findVoucherListPage(scope, filters, ownerId);
            var responses = fixedTableResponses(scope, rows);
            List<ObjectNode> result = new ArrayList<>(rows.size());
            for (int i = 0; i < rows.size(); i++) {
                var row = rows.get(i);
                var response = responseWithSourceTrace(tenantCode, row.voucherId, responses.get(i));
                result.add(projectView(facts, row, response));
            }
            scope.requireViewFieldSession(voucherSessions);
            return new VisibleVoucherPage(List.copyOf(result), total, filters.page(), filters.pageSize(),
                Map.copyOf(statusTotals), List.copyOf(sources), List.copyOf(types));
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ObjectNode detailVisible(long voucherId) {
        return detailVisible(voucherId, null);
    }

    public ObjectNode detailWithOperationHistory(long voucherId) {
        if (TransactionSynchronizationManager.isActualTransactionActive() || voucherHistoryTransaction == null
            || voucherOperationHistory == null || voucherHistoryArchives == null) {
            throw new IllegalStateException("凭证历史读取须从已装配的无事务入口发起");
        }
        return voucherHistoryArchives.read(() -> voucherHistoryTransaction.execute(status ->
            detailVisible(voucherId, null, true)));
    }

    public record AuxiliarySupplementReadVoucher(String periodId, ObjectNode voucher) { }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AuxiliarySupplementReadVoucher> auxiliarySupplementReadVouchers(String tenantCode, int year,
        String versionCode) {
        if (tenantTableRouteService == null || voucherCoreMapper == null) throw new IllegalStateException("凭证固定读取未装配");
        ensureCurrentTenant(tenantCode);
        try (VoucherBusinessScope scope = tenantTableRouteService.currentVoucherBusiness(tenantCode, VoucherBusinessAction.VOUCHER_VIEW)) {
            ViewFacts facts = currentViewFacts(scope);
            var rows = voucherCoreMapper.findVoucherRows(scope, year, null).stream()
                .filter(row -> ("草稿".equals(row.status) || "待复核".equals(row.status) || "已审核".equals(row.status))
                    && VoucherFormalNumber.unposted(row)
                    && versionCode.equals(row.versionCode) && row.periodId != null && row.periodId.length > 0
                    && !viewRoles(facts, row.creatorUserId).isEmpty())
                .toList();
            var entries = voucherCoreMapper.findEntryRows(scope, rows.stream().map(row -> row.voucherId).toList());
            var entryIds = entries.stream().map(entry -> entry.entryId).toList();
            var vouchers = fixedTableResponses(tenantCode, rows, entries,
                voucherCoreMapper.findEntryAuxiliaryRows(scope, entryIds), List.of(), false,
                voucherCoreMapper.findEntryCombinationRows(scope, entryIds));
            List<AuxiliarySupplementReadVoucher> visible = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                var row = rows.get(i);
                visible.add(new AuxiliarySupplementReadVoucher(new String(row.periodId, StandardCharsets.UTF_8),
                    projectView(facts, row, vouchers.get(i))));
            }
            scope.requireViewFieldSession(voucherSessions);
            return List.copyOf(visible);
        }
    }

    /** 账簿穿透核对本次07详情实际读取的原事实，随后沿用原字段授权投影。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ObjectNode detailVisibleForLedger(long voucherId, java.util.function.Consumer<LedgerSourceFacts> verifySource) {
        return detailVisible(voucherId, Objects.requireNonNull(verifySource));
    }

    /** 写入结果中的业务数据也须通过原凭证查看范围与字段投影。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ObjectNode visibleMutationResult(VoucherResponse written) {
        ensureCurrentTenant(written.tenantCode());
        try (VoucherBusinessScope scope = tenantTableRouteService.currentVoucherBusiness(
                written.tenantCode(), VoucherBusinessAction.VOUCHER_VIEW)) {
            ViewFacts facts = currentViewFacts(scope);
            VoucherCoreRow.Voucher row = voucherCoreMapper.findVoucherRow(scope, written.voucherId())
                .orElseThrow(() -> new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND));
            if (!Objects.equals(row.status, written.status())) throw new IllegalStateException("凭证写入后状态已变化");
            if (written.draftRevision() != null && !written.draftRevision().equals(Long.toString(requireDraftRevision(row)))) {
                throw draftRevisionConflict();
            }
            ObjectNode result = projectView(facts, row, written);
            scope.requireViewFieldSession(voucherSessions);
            return result;
        }
    }

    private ObjectNode detailVisible(long voucherId, java.util.function.Consumer<LedgerSourceFacts> verifySource) {
        return detailVisible(voucherId, verifySource, false);
    }

    private ObjectNode detailVisible(long voucherId, java.util.function.Consumer<LedgerSourceFacts> verifySource,
        boolean includeOperationHistory) {
        if (tenantTableRouteService == null || voucherCoreMapper == null || voucherId <= 0) {
            throw new IllegalStateException("凭证固定读取未装配或目标无效");
        }
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        String tenantCode = principal == null ? null : principal.tenantCode();
        ensureCurrentTenant(tenantCode);
        try (VoucherBusinessScope scope = tenantTableRouteService.currentVoucherBusiness(
            tenantCode, VoucherBusinessAction.VOUCHER_VIEW)) {
            ViewFacts facts = currentViewFacts(scope);
            VoucherCoreRow.Voucher row = voucherCoreMapper.findVoucherRow(scope, voucherId)
                .orElseThrow(() -> new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND));
            if (viewRoles(facts, row.creatorUserId).isEmpty()) {
                throw new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND);
            }
            if (verifySource == null) {
                var response = responseWithSourceTrace(fixedTableRecord(scope, row));
                List<VoucherOperation> history = null;
                if (includeOperationHistory) {
                    history = operationHistory(new HistoryTarget(scope, row.voucherId));
                    facts = currentViewFacts(scope);
                    if (viewRoles(facts, row.creatorUserId).isEmpty()) {
                        throw new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND);
                    }
                }
                ObjectNode result = projectView(facts, row, response);
                attachVoucherEntryTemplateRef(scope, voucherId, result);
                if (history != null) result.set("operationHistory", responseJson.valueToTree(history));
                scope.requireViewFieldSession(voucherSessions);
                return result;
            }
            var headers = List.of(row);
            var entries = voucherCoreMapper.findEntryRows(scope, List.of(voucherId));
            var entryIds = entries.stream().map(entry -> entry.entryId).toList();
            var auxiliary = voucherCoreMapper.findEntryAuxiliaryRows(scope, entryIds);
            var combinations = voucherCoreMapper.findEntryCombinationRows(scope, entryIds);
            verifySource.accept(new LedgerSourceFacts(headers, entries, auxiliary, combinations));
            VoucherResponse response = fixedTableResponses(tenantCode, headers, entries, auxiliary,
                voucherCoreMapper.findEntrySourceLineRows(scope, entryIds), false, combinations).getFirst();
            ObjectNode result = projectView(facts, row, responseWithSourceTrace(tenantCode, voucherId, response));
            scope.requireViewFieldSession(voucherSessions);
            return result;
        }
    }

    /** 只从已核实际凭证及当前对象范围的详情读取内签发。 */
    public static final class HistoryTarget {
        private final VoucherBusinessScope scope;
        private final long voucherId;

        private HistoryTarget(VoucherBusinessScope scope, long voucherId) {
            if (voucherId <= 0) throw invalidVoucherHistory();
            this.scope = scope;
            this.voucherId = voucherId;
        }

        public boolean isFor(VoucherBusinessScope candidate) {
            return scope == candidate && scope.matchesOwnerScope(null, scope, VoucherBusinessAction.VOUCHER_VIEW);
        }

        public long getTenantId() { requireBound(); return scope.getTenantId(); }
        public String getTenantCode() { requireBound(); return scope.getTenantCode(); }
        public long getVoucherId() { requireBound(); return voucherId; }

        private void requireBound() {
            if (!isFor(scope)) throw invalidVoucherHistory();
        }
    }

    private record VoucherOperation(String eventId, String actionType, String changeSummary, String occurredAt,
        String operatorUsername, String operatorName, String actorKind) { }

    private record VoucherHistoryEvent(VoucherOperation operation, Long actorUserId, boolean crossTenant,
        String sourceTenantCode, Integer eventSchemaVersion) { }

    private List<VoucherOperation> operationHistory(HistoryTarget target) {
        var archived = voucherHistoryArchives.voucherHistory(target);
        var online = voucherOperationHistory.find(target.scope, target);
        var operations = new LinkedHashMap<Long, VoucherHistoryEvent>();
        for (var source : List.of(archived, online)) {
            for (AuditEvent event : source) {
                if (event.eventId() <= 0 || !target.getTenantCode().equals(event.tenantCode())
                    || !"07".equals(event.moduleCode()) || !"VOUCHER".equals(event.targetType())
                    || !Long.toString(target.getVoucherId()).equals(event.targetCode())
                    || event.action() == null || event.action().isBlank() || event.occurredAtIso() == null) {
                    throw invalidVoucherHistory();
                }
                String occurredAt;
                try {
                    occurredAt = java.time.Instant.parse(event.occurredAtIso()).toString();
                } catch (java.time.format.DateTimeParseException invalid) {
                    throw invalidVoucherHistory();
                }
                var facts = event.readFacts();
                if (facts == null) throw invalidVoucherHistory();
                var item = new VoucherOperation(Long.toString(event.eventId()), event.action(),
                    Objects.requireNonNullElse(event.changeSummary(), ""), occurredAt,
                    facts.username(), event.operator(), facts.actorKind());
                var observed = new VoucherHistoryEvent(item, facts.userId(), event.crossTenant(),
                    event.sourceTenantCode(), event.eventSchemaVersion());
                var prior = operations.putIfAbsent(event.eventId(), observed);
                if (prior != null && !prior.equals(observed)) throw invalidVoucherHistory();
            }
        }
        return operations.values().stream().map(VoucherHistoryEvent::operation).sorted(java.util.Comparator
            .comparing((VoucherOperation item) -> java.time.Instant.parse(item.occurredAt()))
            .thenComparingLong(item -> Long.parseLong(item.eventId())).reversed()).toList();
    }

    private static BusinessException invalidVoucherHistory() {
        return new BusinessException(1090, "凭证操作历史不可核实", HttpStatus.SERVICE_UNAVAILABLE);
    }

    private void attachVoucherEntryTemplateRef(VoucherBusinessScope scope, long voucherId, ObjectNode result) {
        VoucherEntryTemplateSnapshotMapper.SnapshotRow snapshot;
        try {
            snapshot = entryTemplateSnapshots.entrySnapshot(scope, voucherId);
        } catch (DataAccessException unavailable) {
            LOG.debug("凭证模板来源补充读取失败，异常类型={}", unavailable.getClass().getSimpleName());
            return;
        }
        if (snapshot == null || !Integer.valueOf(1).equals(snapshot.withoutBusinessSource)
            || snapshot.templateId == null || snapshot.templateId <= 0) return;
        ObjectNode history = null;
        try {
            history = VoucherEntryTemplateSnapshotMapper.knownHistoryForRead(snapshot);
        } catch (BusinessException unavailable) {
            if (unavailable.code() != 2407 || unavailable.status() != HttpStatus.CONFLICT) throw unavailable;
            LOG.debug("凭证详情模板版本待核实");
        }
        var reference = result.putObject("entryTemplateRef").put("templateId", snapshot.templateId.toString());
        if (history == null) reference.putNull("templateVersionNo");
        else {
            var applications = history.required("applications");
            reference.set("templateVersionNo", applications.get(applications.size() - 1).required("templateVersionNo"));
        }
    }

    void requireSnapshotVoucherVisible(VoucherBusinessScope scope, long voucherId) {
        ViewFacts facts = currentViewFacts(scope);
        var voucher = voucherCoreMapper.findVoucherRow(scope, voucherId)
            .orElseThrow(() -> new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND));
        if (viewRoles(facts, voucher.creatorUserId).isEmpty()) {
            throw new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND);
        }
        scope.requireViewFieldSession(voucherSessions);
    }

    private record ViewFacts(JwtUserPrincipal principal,
        com.fms.auth.CurrentTenantFieldPermissionReader.CurrentHomeFieldFacts header,
        com.fms.auth.CurrentTenantFieldPermissionReader.CurrentHomeFieldFacts entry) { }

    private ViewFacts currentViewFacts(VoucherBusinessScope scope) {
        if (voucherFieldPermissions == null || voucherSessions == null) throw new IllegalStateException("凭证字段权限来源未装配");
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        if (principal == null || principal.isCrossTenant() || !scope.getTenantCode().equals(principal.homeTenantCode())) {
            throw new IllegalStateException("凭证读取主体不一致");
        }
        var header = voucherFieldPermissions.readCurrentVoucherViewFieldFacts(scope,
            VoucherAuditFieldCatalog.VOUCHER, VoucherAuditFieldCatalog.configurableSensitiveFields(VoucherAuditFieldCatalog.VOUCHER), voucherSessions);
        var entry = voucherFieldPermissions.readCurrentVoucherViewFieldFacts(scope,
            VoucherAuditFieldCatalog.ENTRY, VoucherAuditFieldCatalog.configurableSensitiveFields(VoucherAuditFieldCatalog.ENTRY), voucherSessions);
        if (!header.grant().equals(entry.grant())) throw new IllegalStateException("凭证读取动作角色事实不一致");
        return new ViewFacts(principal, header, entry);
    }

    private Set<Long> viewRoles(ViewFacts facts, Long creatorUserId) {
        return applicableVoucherRoles(facts.header().grant(), facts.principal(), creatorUserId);
    }

    private Set<Long> applicableVoucherRoles(ActionGrant grant, JwtUserPrincipal principal, Long creatorUserId) {
        Set<Long> applicable = new java.util.TreeSet<>();
        for (var role : grant.grantingRoles()) {
            if (role.roleId() == null || role.roleId() <= 0 || !role.enabled()
                || !role.permissions().contains(grant.permission()) || role.dataScope() == null) {
                throw new IllegalStateException("凭证读取动作角色事实无效");
            }
            if (role.dataScope() == com.fms.role.DataScope.ALL) applicable.add(role.roleId());
            else if (role.dataScope() == com.fms.role.DataScope.SELF) {
                if (creatorUserId != null && creatorUserId.longValue() == principal.userId()) {
                    applicable.add(role.roleId());
                }
            } else throw new IllegalStateException("凭证读取范围未登记");
        }
        return Set.copyOf(applicable);
    }

    private ObjectNode projectView(ViewFacts facts, VoucherCoreRow.Voucher row, VoucherResponse source) {
        if (row.voucherId == null || row.voucherId.longValue() != source.voucherId()
            || !facts.principal().homeTenantCode().equals(source.tenantCode())) {
            throw new IllegalStateException("凭证读取投影目标不一致");
        }
        Set<Long> roles = viewRoles(facts, row.creatorUserId);
        if (roles.isEmpty()) throw new IllegalStateException("凭证读取对象不在授权范围");
        var headerPolicy = com.fms.auth.RoleFieldPermissionPolicy.resolve(VoucherAuditFieldCatalog.VOUCHER,
            roles, VoucherAuditFieldCatalog.configurableSensitiveFields(VoucherAuditFieldCatalog.VOUCHER), facts.header().rules());
        var entryPolicy = com.fms.auth.RoleFieldPermissionPolicy.resolve(VoucherAuditFieldCatalog.ENTRY,
            roles, VoucherAuditFieldCatalog.configurableSensitiveFields(VoucherAuditFieldCatalog.ENTRY), facts.entry().rules());
        FieldAccessLevel debitAccess = entryPolicy.access("debitAmount");
        FieldAccessLevel creditAccess = entryPolicy.access("creditAmount");
        ObjectNode raw = AUDIT_JSON.createObjectNode();
        raw.put("year", source.year()); raw.put("month", source.month()); raw.put("versionCode", source.versionCode());
        raw.put("voucherType", source.voucherType()); raw.put("internalNo", source.internalNo());
        raw.put("formalNo", "已记账".equals(source.status()) ? source.formalNo() : null);
        raw.put("businessNo", source.businessNo());
        raw.put("voucherTypeId", source.voucherTypeId());
        raw.put("sequenceNo", source.sequenceNo());
        raw.put("voucherDate", source.voucherDate() == null ? null : source.voucherDate().toString());
        raw.put("summary", source.summary()); raw.put("source", source.source()); raw.put("sourceNo", source.sourceNo());
        raw.put("attachmentCount", source.attachmentCount());
        if (source.sourceVersion() == null) raw.putNull("sourceVersion"); else raw.put("sourceVersion", source.sourceVersion());
        raw.put("sourceRequestId", source.sourceRequestId()); raw.put("sourceDocumentType", source.sourceDocumentType());
        raw.put("status", source.status()); raw.put("totalDebit", source.totalDebit()); raw.put("totalCredit", source.totalCredit());
        raw.put("createdBy", row.createdBy);
        raw.put("createdAt", row.createdAt);
        raw.put("reviewedBy", row.reviewedBy);
        raw.put("reviewedAt", row.reviewedAt);
        raw.put("postedBy", row.postedBy);
        raw.put("postedAt", row.postedAt);
        if (row.submissionVersion == null) raw.putNull("submissionVersion"); else raw.put("submissionVersion", row.submissionVersion);
        ObjectNode result = AUDIT_JSON.createObjectNode();
        result.put("voucherId", Long.toString(source.voucherId())); result.put("tenantCode", source.tenantCode());
        result.put("draftRevision", Long.toString(requireDraftRevision(row)));
        copyVisibleFields(raw, result, VIEW_HEADER_FIELDS, VoucherAuditFieldCatalog.configurableSensitiveFields(VoucherAuditFieldCatalog.VOUCHER), headerPolicy, entryPolicy);
        if (source.entries() == null) result.putNull("entries");
        else {
            ArrayNode lines = result.putArray("entries");
            for (VoucherEntryResponse entry : source.entries()) {
                ObjectNode values = AUDIT_JSON.createObjectNode();
                values.put("entryId", Long.toString(entry.entryId())); values.put("lineNo", entry.lineNo());
                values.put("subjectCode", entry.subjectCode()); values.put("subjectName", entry.subjectName());
                values.put("summary", entry.summary()); values.put("debitAmount", entry.debitAmount());
                values.put("creditAmount", entry.creditAmount()); values.put("cashFlowItemKey", entry.cashFlowItemKey());
                values.set("auxiliaries", AUDIT_JSON.valueToTree(entry.auxiliaries()));
                values.put("sourceLineNo", entry.sourceLineNo()); values.put("sourceAggregationKey", entry.sourceAggregationKey());
                if (entry.sourceRuleEntrySequence() == null) values.putNull("sourceRuleEntrySequence");
                else values.put("sourceRuleEntrySequence", entry.sourceRuleEntrySequence());
                values.set("sourceLineNos", AUDIT_JSON.valueToTree(entry.sourceLineNos()));
                ObjectNode visible = lines.addObject();
                copyVisibleFields(values, visible, VIEW_ENTRY_FIELDS, VoucherAuditFieldCatalog.configurableSensitiveFields(VoucherAuditFieldCatalog.ENTRY), entryPolicy, null);
                if (entry.debitAmount() != null && debitAccess.canReadPlain()) {
                    visible.put("debitAmountText", entry.debitAmount().toPlainString());
                }
                if (entry.creditAmount() != null && creditAccess.canReadPlain()) {
                    visible.put("creditAmountText", entry.creditAmount().toPlainString());
                }
                var auxiliaryAccess = entryPolicy.access("auxiliaries");
                if (auxiliaryAccess == FieldAccessLevel.MASKED) visible.put("auxiliaries", "***");
                if (entry.combinations() != null && auxiliaryAccess.canReadPlain()) {
                    ArrayNode combinations = visible.putArray("combinations");
                    for (VoucherEntryCombination combination : entry.combinations()) {
                        ObjectNode group = combinations.addObject();
                        group.set("items", AUDIT_JSON.valueToTree(combination.items()));
                        putCombinationAmount(group, "debit", combination.debit(), debitAccess);
                        putCombinationAmount(group, "credit", combination.credit(), creditAccess);
                    }
                }
            }
        }
        return result;
    }

    private static void putCombinationAmount(ObjectNode group, String field, BigDecimal amount, FieldAccessLevel access) {
        if (access == FieldAccessLevel.HIDDEN) return;
        if (amount == null) group.putNull(field);
        else group.put(field, access == FieldAccessLevel.MASKED ? "***" : amount.toPlainString());
    }

    private static void copyVisibleFields(ObjectNode raw, ObjectNode target, Set<String> names,
        Set<String> sensitive, com.fms.auth.RoleFieldPermissionPolicy policy,
        com.fms.auth.RoleFieldPermissionPolicy entryPolicy) {
        for (String name : names) {
            JsonNode value = raw.get(name);
            if (value == null) throw new IllegalStateException("凭证投影字段来源缺失");
            if (!sensitive.contains(name)) { target.set(name, value); continue; }
            var level = policy.access(name);
            if (entryPolicy != null && ("totalDebit".equals(name) || "totalCredit".equals(name))) {
                for (var related : List.of(policy.access("totalDebit"), policy.access("totalCredit"),
                        entryPolicy.access("debitAmount"), entryPolicy.access("creditAmount"))) {
                    level = level.minimum(related);
                }
            }
            if (level.canReadPlain() || level == com.fms.auth.FieldAccessLevel.MASKED && value.isNull()) target.set(name, value);
            else if (level == com.fms.auth.FieldAccessLevel.MASKED) target.put(name, "***");
        }
    }
    /** 只从本次目标凭证行锁后读回的待复核事实构造。 */
    public static final class CrossVoucherTargetProof {
        private final TenantTableRouteService.CrossTenantVoucherWriteScope scope;
        private final Thread owner = Thread.currentThread();
        private final long voucherId;
        private final int year, month, submissionVersion;
        private final Long creatorUserId;
        private final String internalNo;

        private CrossVoucherTargetProof(TenantTableRouteService.CrossTenantVoucherWriteScope scope,
                VoucherCoreRow.Voucher row) {
            if (scope == null || row == null || row.voucherId == null || row.voucherId <= 0
                || row.year == null || row.year <= 0 || row.month == null || row.month < 1 || row.month > 12
                || row.submissionVersion == null || row.submissionVersion < 0 || !"待复核".equals(row.status)
                || row.internalNo == null || row.internalNo.isBlank()
                || row.creatorUserId != null && row.creatorUserId <= 0) {
                throw new IllegalStateException("跨企待复核目标事实无效");
            }
            this.scope = scope; this.voucherId = row.voucherId; this.year = row.year; this.month = row.month;
            this.submissionVersion = row.submissionVersion; this.creatorUserId = row.creatorUserId; this.internalNo = row.internalNo;
        }
        public boolean isFor(TenantTableRouteService.CrossTenantVoucherWriteScope candidate) {
            return owner == Thread.currentThread() && scope == candidate;
        }
        public long voucherId() { return voucherId; }
        public int year() { return year; }
        public int month() { return month; }
        public int submissionVersion() { return submissionVersion; }
        public Long creatorUserId() { return creatorUserId; }
        public String internalNo() { return internalNo; }
    }

    /** 仅在原目标影响一行、写后回读与关联完成后签发；通知完成后方可绑定审计。 */
    public static final class CrossVoucherReviewWriteIntent {
        private final TenantTableRouteService.CrossTenantVoucherWriteScope scope;
        private final com.fms.audit.CrossTenantBusinessReadAuditService.Proof proof;
        private final CrossVoucherTargetProof target;
        private final boolean returned;
        private final String beforeSnapshot, afterSnapshot;
        private final AuditEventIdentity sourceIdentity;
        private final Thread owner = Thread.currentThread();

        private CrossVoucherReviewWriteIntent(TenantTableRouteService.CrossTenantVoucherWriteScope scope,
                com.fms.audit.CrossTenantBusinessReadAuditService.Proof proof, CrossVoucherTargetProof target,
                VoucherCoreRow.Voucher before, VoucherCoreRow.Voucher after, String returnReason) {
            if (scope == null || proof == null || target == null || !target.isFor(scope) || !scope.isFor(proof)
                || before == null || after == null || before.voucherId == null || after.voucherId == null
                || before.voucherId.longValue() != target.voucherId() || !before.voucherId.equals(after.voucherId)
                || !"待复核".equals(before.status) || before.submissionVersion == null
                || before.submissionVersion != target.submissionVersion()
                || !Objects.equals(before.submissionVersion, after.submissionVersion)
                || !Objects.equals(before.creatorUserId, after.creatorUserId)
                || !sameCrossReviewUnaffected(before, after)
                || !(proof.isVoucherReviewReturn() ? "草稿" : "已审核").equals(after.status)) {
                throw new IllegalStateException("跨企凭证写后事实不一致");
            }
            this.scope = scope; this.proof = proof; this.target = target; this.returned = proof.isVoucherReviewReturn();
            ObjectNode left = crossReviewStatusSnapshot(before);
            ObjectNode right = crossReviewStatusSnapshot(after);
            retainChangedAuditFields(left, right);
            if (returned) recordReviewReturnDetails(right, target.submissionVersion(), returnReason);
            this.beforeSnapshot = left.toString(); this.afterSnapshot = right.toString();
            this.sourceIdentity = voucherReviewAuditIdentity(returned ? VoucherAuditOperation.RETURN
                : VoucherAuditOperation.REVIEW, after.businessNo, target.submissionVersion());
        }
        public boolean matches(com.fms.audit.CrossTenantBusinessReadAuditService.Proof candidate, boolean isReturn) {
            return owner == Thread.currentThread() && candidate == proof && returned == isReturn
                && target.isFor(scope) && scope.isFor(proof);
        }
        public long targetVoucherId() { return target.voucherId(); }
        public String beforeSnapshot() { return beforeSnapshot; }
        public String afterSnapshot() { return afterSnapshot; }
        public AuditEventIdentity sourceIdentity() { return sourceIdentity; }
    }

    /** 从原锁定凭证签出的归档身份，先于任何复核或退回写入。 */
    public static final class CrossVoucherArchiveIntent {
        private final TenantTableRouteService.CrossTenantVoucherWriteScope scope;
        private final CrossVoucherTargetProof target;
        private final AuditEventIdentity identity;

        private CrossVoucherArchiveIntent(TenantTableRouteService.CrossTenantVoucherWriteScope scope,
            CrossVoucherTargetProof target, AuditEventIdentity identity) {
            this.scope = scope;
            this.target = target;
            this.identity = identity;
        }

        public AuditEventIdentity sourceFor(com.fms.audit.CrossTenantBusinessReadAuditService.Proof proof) {
            if (!target.isFor(scope) || !scope.isFor(proof)) throw new IllegalStateException("跨企凭证归档来源不可核");
            return identity;
        }
    }

    /** 退回通知仅消费真实写后目标、制单主体和同事务来源。 */
    public static final class VoucherReviewReturnProof {
        private final TenantTableRouteService.CrossTenantVoucherWriteScope scope;
        private final CrossVoucherReviewWriteIntent intent;
        private final CrossVoucherTargetProof target;
        private VoucherReviewReturnProof(TenantTableRouteService.CrossTenantVoucherWriteScope scope,
                CrossVoucherReviewWriteIntent intent, CrossVoucherTargetProof target) {
            this.scope = scope; this.intent = intent; this.target = target;
            requireCurrent();
        }
        public void requireCurrent() {
            scope.requireCurrent();
            if (!scope.isReturnAction() || target == null || !target.isFor(scope)
                || intent == null || intent.scope != scope || intent.target != target || !intent.returned) {
                throw new IllegalStateException("凭证退回通知来源不可核");
            }
        }
        public void requireNoticePreparation(com.fms.wecom.WecomNoticeBindingService.CrossVoucherPrepared prepared) {
            requireCurrent();
            if (intent.proof.voucherReturnNoticePreparation() != prepared) {
                throw new IllegalStateException("凭证退回通知预锁来源不一致");
            }
        }        public TenantTableRouteService.CrossTenantVoucherWriteScope scope() { requireCurrent(); return scope; }
        public long tenantId() { requireCurrent(); return scope.getTenantId(); }
        public String tenantCode() { requireCurrent(); return scope.getTenantCode(); }
        public long voucherId() { requireCurrent(); return target.voucherId(); }
        public int submissionVersion() { requireCurrent(); return target.submissionVersion(); }
        public Long creatorUserId() { requireCurrent(); return target.creatorUserId(); }
        public String internalNo() { requireCurrent(); return target.internalNo(); }
        public long actorUserId() { requireCurrent(); return scope.getActorUserId(); }
        public String actorUsername() { requireCurrent(); return scope.getActorUsername(); }
        public String actorHomeTenantCode() { requireCurrent(); return scope.getActorHomeTenantCode(); }
        public long getVoucherId() { return voucherId(); }
        public int getSubmissionVersion() { return submissionVersion(); }
        public Long getCreatorUserId() { return creatorUserId(); }
        public long getActorUserId() { return actorUserId(); }
        public String getSourceProofRef() {
            requireCurrent();
            AuditEventIdentity source = intent.sourceIdentity();
            return source == null ? null : source.sourceNamespace() + ":" + source.eventKey();
        }
    }

    /** 已在凭证原事务读回的提交、退回或记账结果，只用于该事务内的通知写入。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class VoucherNoticeProof {
        private final VoucherBusinessScope scope;
        private final BusinessWriteRoute route;
        private final ExternalVoucherWriteScope externalScope;
        private final TenantTableRouteService.NoticePublishIntent noticeIntent;
        private final long voucherId;
        private final int submissionVersion;
        private final Long creatorUserId;
        private final boolean sameAuditorAllowed;
        private final String actorKind;
        private final Long actorUserId;
        private final String sourceProofRef;
        private final NoticeType noticeType;
        private final String resultRevision;

        private VoucherNoticeProof(VoucherBusinessScope scope, BusinessWriteRoute route,
                TenantTableRouteService.NoticePublishIntent noticeIntent, VoucherCoreRow.Voucher row,
                boolean sameAuditorAllowed, NoticeType noticeType, String sourceProofRef) {
            this(scope, route, null, noticeIntent, row, sameAuditorAllowed, "USER", route.getNoticeUserId(), sourceProofRef, noticeType);
        }

        private VoucherNoticeProof(VoucherBusinessScope scope, BusinessWriteRoute route,
                ExternalVoucherWriteScope externalScope, TenantTableRouteService.NoticePublishIntent noticeIntent,
                VoucherCoreRow.Voucher row, boolean sameAuditorAllowed, String actorKind, Long actorUserId,
                String sourceProofRef, NoticeType noticeType) {
            this.scope = scope;
            this.route = route;
            this.externalScope = externalScope;
            this.noticeIntent = noticeIntent;
            this.voucherId = row.voucherId;
            this.submissionVersion = row.submissionVersion;
            this.creatorUserId = row.creatorUserId;
            this.sameAuditorAllowed = sameAuditorAllowed;
            this.actorKind = actorKind;
            this.actorUserId = actorUserId;
            this.sourceProofRef = sourceProofRef;
            this.noticeType = noticeType;
            this.resultRevision = noticeType == NoticeType.VOUCHER_POSTED ? row.postedAt : Integer.toString(submissionVersion);
            requireCurrent();
        }

        public void requireCurrent() {
            if (externalScope != null) {
                externalScope.checkCurrentAction();
                var actor = externalScope.auditIdentity();
                if (noticeIntent.getTenantId() == null || noticeIntent.getTenantId() <= 0
                    || !externalScope.getTenantCode().equals(noticeIntent.getTenantCode())
                    || !actor.actorKind().equals(actorKind) || !Objects.equals(actor.operatorUserId(), actorUserId)) {
                    throw new TenantLifecycleFenceException("外部凭证待复核通知来源不一致");
                }
                return;
            }
            scope.checkCurrentAction();
            if (noticeIntent.getTenantId() == null || route.getTenantId() != noticeIntent.getTenantId()
                || !route.getTenantCode().equals(scope.getTenantCode()) || !route.getTenantCode().equals(noticeIntent.getTenantCode())) {
                throw new TenantLifecycleFenceException("凭证待复核通知来源企业不一致");
            }
        }

        public long voucherId() { return voucherId; }
        public int submissionVersion() { return submissionVersion; }
        public Long creatorUserId() { return creatorUserId; }
        public boolean sameAuditorAllowed() { return sameAuditorAllowed; }
        public Long actorUserId() { return actorUserId; }
        public String actorKind() { return actorKind; }
        public String sourceProofRef() { return sourceProofRef; }
        public NoticeType noticeType() { return noticeType; }
        public String resultRevision() { return resultRevision; }
        public TenantTableRouteService.NoticePublishIntent noticeIntent() { requireCurrent(); return noticeIntent; }
        public String eventKey() {
            return "voucher:" + voucherId + switch (noticeType) {
                case VOUCHER_REVIEW_RETURNED -> ":review-returned:";
                case VOUCHER_PENDING_REVIEW -> ":pending-review:";
                case VOUCHER_POSTED -> ":posted:";
                default -> throw new TenantLifecycleFenceException("凭证通知来源类型不可核");
            } + resultRevision;
        }
    }

    private static boolean sameCrossReviewUnaffected(VoucherCoreRow.Voucher before, VoucherCoreRow.Voucher after) {
        return Objects.equals(before.year, after.year) && Objects.equals(before.month, after.month)
            && Objects.equals(before.businessNo, after.businessNo)
            && java.util.Arrays.equals(before.periodId, after.periodId) && Objects.equals(before.versionCode, after.versionCode)
            && Objects.equals(before.voucherType, after.voucherType) && Objects.equals(before.internalNo, after.internalNo)
            && Objects.equals(before.voucherTypeId, after.voucherTypeId) && Objects.equals(before.sequenceNo, after.sequenceNo)
            && Objects.equals(before.formalNo, after.formalNo) && Objects.equals(before.voucherDate, after.voucherDate)
            && Objects.equals(before.summary, after.summary) && Objects.equals(before.source, after.source)
            && Objects.equals(before.sourceNo, after.sourceNo) && Objects.equals(before.sourceVersion, after.sourceVersion)
            && Objects.equals(before.createdBy, after.createdBy) && Objects.equals(before.createdAt, after.createdAt)
            && Objects.equals(before.postedBy, after.postedBy) && Objects.equals(before.postedAt, after.postedAt)
            && Objects.equals(before.entriesIsNull, after.entriesIsNull) && Objects.equals(before.everPosted, after.everPosted);
    }

    private static ObjectNode crossReviewStatusSnapshot(VoucherCoreRow.Voucher row) {
        ObjectNode result = AUDIT_JSON.createObjectNode();
        result.put("format", "voucher_audit_v1"); result.put("resource", VoucherAuditFieldCatalog.VOUCHER);
        result.put("exists", true); result.put("voucherId", Long.toString(row.voucherId));
        if (row.creatorUserId == null) result.putNull("creatorUserId");
        else result.put("creatorUserId", Long.toString(row.creatorUserId));
        ObjectNode fields = result.putObject("fields").putObject(VoucherAuditFieldCatalog.VOUCHER);
        if (row.businessNo != null) fields.put("businessNo", row.businessNo);
        fields.put("status", row.status); fields.put("submissionVersion", row.submissionVersion);
        fields.put("reviewedBy", row.reviewedBy); fields.put("reviewedAt", row.reviewedAt);
        return result;
    }
    public record CrossVoucherReviewResult(@com.fasterxml.jackson.databind.annotation.JsonSerialize(using = com.fasterxml.jackson.databind.ser.std.ToStringSerializer.class) long voucherId, String status, int submissionVersion) { }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY,
        isolation = Isolation.READ_COMMITTED)
    public List<CrossVoucherReviewResult> batchCrossVoucherReview(
            com.fms.audit.CrossTenantBusinessReadAuditService.Proof proof, VoucherBatchRequest request) {
        if (proof == null || request == null || request.voucherIds() == null || request.voucherIds().isEmpty()) {
            throw new IllegalArgumentException("跨企批量复核目标为空");
        }
        var sorted = new java.util.TreeSet<Long>();
        for (Long id : request.voucherIds()) {
            if (id == null || id <= 0 || !sorted.add(id)) throw new IllegalArgumentException("跨企批量复核目标无效或重复");
        }
        var requestedVersions = request.expectedVersions();
        if (requestedVersions == null || requestedVersions.size() != sorted.size()) {
            throw new BusinessException(90130001, "请提供全部待复核凭证的提交版本", HttpStatus.BAD_REQUEST);
        }
        Map<Long, Integer> versions = new LinkedHashMap<>();
        for (Long id : sorted) {
            var version = requestedVersions.get(id.toString());
            if (version == null || !version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() < 0) {
                throw new BusinessException(90130001, "待复核凭证提交版本无效", HttpStatus.BAD_REQUEST);
            }
            versions.put(id, version.intValue());
        }
        Map<Long, CrossVoucherReviewResult> written = new LinkedHashMap<>();
        for (var entry : versions.entrySet()) {
            written.put(entry.getKey(), writeCrossVoucherReview(proof, entry.getKey(), entry.getValue()));
        }
        return request.voucherIds().stream().map(written::get).toList();
    }
    /** 由13外层原可写主事务调用；不从跨企身份转换为本企写能力。 */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY,
        isolation = Isolation.READ_COMMITTED)
    public CrossVoucherReviewResult writeCrossVoucherReview(
            com.fms.audit.CrossTenantBusinessReadAuditService.Proof proof, long voucherId, Integer expectedVersion) {
        return writeCrossVoucherReview(proof, voucherId, expectedVersion, null);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY,
        isolation = Isolation.READ_COMMITTED)
    public CrossVoucherReviewResult writeCrossVoucherReview(
            com.fms.audit.CrossTenantBusinessReadAuditService.Proof proof, long voucherId, Integer expectedVersion,
            String returnReason) {
        if (expectedVersion == null || expectedVersion < 0) {
            throw new BusinessException(90130001, "请提供待复核凭证的提交版本", HttpStatus.BAD_REQUEST);
        }
        if (proof == null || voucherId <= 0 || voucherCoreMapper == null || tenantTableRouteService == null
            || voucherSessions == null || businessVoucherLinkService == null || noticeService == null) {
            throw new IllegalStateException("跨企凭证复核写入依赖或目标无效");
        }
        if (proof.isVoucherReviewReturn()) requireReviewReturnReason(returnReason);
        try (var scope = tenantTableRouteService.currentCrossTenantVoucherReviewWrite(proof)) {
            scope.requireSession(voucherSessions);
            VoucherCoreRow.Voucher before = voucherCoreMapper.lockCrossVoucherReviewTarget(scope, voucherId)
                .orElseThrow(() -> new BusinessException(2401, "待复核凭证不存在", HttpStatus.NOT_FOUND));
            if (before.voucherId == null || before.voucherId.longValue() != voucherId) {
                throw new IllegalStateException("跨企凭证锁定目标不一致");
            }
            if (java.util.stream.Stream.of(before.formalNo, before.postedBy, before.postedAt)
                .anyMatch(value -> value != null && !value.isBlank()) || Integer.valueOf(1).equals(before.everPosted)) {
                throw new BusinessException(2413, "已有记账事实的凭证须按来源办理更正", HttpStatus.CONFLICT);
            }
            if (!Integer.valueOf(0).equals(before.everPosted)) throw unknownPostingHistory();
            CrossVoucherTargetProof target = new CrossVoucherTargetProof(scope, before);
            if (target.submissionVersion() != expectedVersion) {
                throw new BusinessException(90130004, "凭证已重新提交，请刷新后再复核", HttpStatus.CONFLICT);
            }
            scope.bindLockedTarget(target);
            if (!proof.voucherWriteAllowsSameAuditor()) {
                if (target.creatorUserId() == null) throw new IllegalStateException("凭证制单主体未知，复核职责不可核");
                if (target.creatorUserId().longValue() == scope.getActorUserId()) {
                    throw new BusinessException(2416, "复核人与制单人不能为同一人", HttpStatus.BAD_REQUEST);
                }
            }
            periodService.ensureAccountingMutationAllowed(scope);
            if (proof.isPlanningVoucherArchive()) {
                var identity = voucherReviewAuditIdentity(proof.isVoucherReviewReturn() ? VoucherAuditOperation.RETURN
                    : VoucherAuditOperation.REVIEW, before.businessNo, target.submissionVersion());
                proof.captureVoucherArchiveSource(new CrossVoucherArchiveIntent(scope, target, identity));
                return new CrossVoucherReviewResult(voucherId, before.status, target.submissionVersion());
            }
            String reviewedAt = proof.isVoucherReviewReturn() ? null : LocalDateTime.now().withNano(0).toString();
            if (voucherCoreMapper.updateCrossVoucherReview(scope, reviewedAt) != 1) {
                throw new IllegalStateException("跨企凭证复核写入数量不符");
            }
            VoucherCoreRow.Voucher after = voucherCoreMapper.readCrossVoucherReviewWritten(scope);
            if (proof.isVoucherReviewReturn()) {
                if (!"".equals(after.reviewedBy) || after.reviewedAt != null) {
                    throw new IllegalStateException("跨企退回后的复核事实不一致");
                }
            } else if (!scope.getActorUsername().equals(after.reviewedBy)
                || !Objects.equals(storedTime(reviewedAt), storedTime(after.reviewedAt))) {
                throw new IllegalStateException("跨企复核后的操作人与时间不一致");
            }
            businessVoucherLinkService.updateCrossVoucherReviewStatus(scope);
            CrossVoucherReviewWriteIntent intent = new CrossVoucherReviewWriteIntent(scope, proof, target, before, after, returnReason);
            if (proof.isVoucherReviewReturn()) {
                noticeService.publishCrossVoucherReviewReturned(new VoucherReviewReturnProof(scope, intent, target),
                    proof.voucherReturnNoticePreparation());
            }
            proof.bindVoucherWrite(intent);
            scope.complete(intent);
            return new CrossVoucherReviewResult(after.voucherId, after.status, after.submissionVersion);
        }
    }
    /** 仅由已完成的07实际读取签发，关联同一个跨企审计证明和真实目标。 */
    public static final class CrossVoucherReviewReadIntent {
        private final com.fms.audit.CrossTenantBusinessReadAuditService.Proof proof;
        private final Thread owner = Thread.currentThread();
        private final Long voucherId;

        private CrossVoucherReviewReadIntent(com.fms.audit.CrossTenantBusinessReadAuditService.Proof proof, Long voucherId) {
            this.proof = Objects.requireNonNull(proof);
            if (voucherId != null && voucherId <= 0) throw new IllegalArgumentException("凭证目标无效");
            this.voucherId = voucherId;
        }
        public boolean matches(com.fms.audit.CrossTenantBusinessReadAuditService.Proof candidate, boolean detail) {
            return owner == Thread.currentThread() && proof == candidate && detail == (voucherId != null);
        }
        public String targetType() { return voucherId == null ? "VOUCHER_REVIEW" : "VOUCHER"; }
        public String targetCode() { return voucherId == null ? "review_list" : Long.toString(voucherId); }
    }

    /** 13复核包只交付复核所需字段，外部来源与完整详情另循原授权。 */
    public record CrossVoucherReviewEntry(int lineNo, String subjectCode, String subjectName, String summary,
        BigDecimal debitAmount, BigDecimal creditAmount, List<VoucherEntryAuxiliaryResponse> auxiliaries,
        String cashFlowItemKey) { }
    public record CrossVoucherReviewResponse(@com.fasterxml.jackson.databind.annotation.JsonSerialize(using = com.fasterxml.jackson.databind.ser.std.ToStringSerializer.class) long voucherId, String tenantCode, int year, int month,
        String voucherType, String internalNo, LocalDate voucherDate, String summary, String status,
        int submissionVersion, BigDecimal totalDebit, BigDecimal totalCredit, List<CrossVoucherReviewEntry> entries) { }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY,
        isolation = Isolation.READ_COMMITTED)
    public List<CrossVoucherReviewResponse> listCrossVoucherReview(
        com.fms.audit.CrossTenantBusinessReadAuditService.Proof proof, String tenantCode, int year, Integer month) {
        if (tenantTableRouteService == null || voucherCoreMapper == null || year < 1
            || month != null && (month < 1 || month > 12)) throw new IllegalArgumentException("凭证查询条件无效");
        try (CrossTenantVoucherReadScope scope = tenantTableRouteService.currentCrossTenantVoucherReviewRead(proof)) {
            if (!scope.isForVoucherReview(proof)) throw new IllegalStateException("跨企凭证来源不一致");
            requireRequestedTenant(tenantCode, scope.getTenantCode());
            List<VoucherCoreRow.Voucher> rows = voucherCoreMapper.findCrossTenantVoucherRows(scope, year, month);
            Set<Long> ids = new HashSet<>();
            for (VoucherCoreRow.Voucher row : rows) {
                if (row.voucherId == null || row.voucherId <= 0 || !ids.add(row.voucherId)
                    || !"待复核".equals(row.status) || row.year == null || row.year != year
                    || month != null && !month.equals(row.month) || row.submissionVersion == null) {
                    throw new IllegalStateException("跨企待复核凭证读取事实不一致");
                }
            }
            List<VoucherResponse> read = fixedTableResponses(scope, rows);
            List<CrossVoucherReviewResponse> result = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) result.add(crossReviewProjection(rows.get(i), read.get(i)));
            proof.bindVoucherRead(new CrossVoucherReviewReadIntent(proof, null));
            return List.copyOf(result);
        }
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY,
        isolation = Isolation.READ_COMMITTED)
    public CrossVoucherReviewResponse detailCrossVoucherReview(
        com.fms.audit.CrossTenantBusinessReadAuditService.Proof proof, long voucherId) {
        if (tenantTableRouteService == null || voucherCoreMapper == null || voucherId <= 0) {
            throw new IllegalArgumentException("凭证目标无效");
        }
        try (CrossTenantVoucherReadScope scope = tenantTableRouteService.currentCrossTenantVoucherReviewRead(proof)) {
            if (!scope.isForVoucherReview(proof)) throw new IllegalStateException("跨企凭证来源不一致");
            VoucherCoreRow.Voucher row = voucherCoreMapper.findCrossTenantVoucherRow(scope, voucherId)
                .orElseThrow(() -> new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND));
            if (row.voucherId == null || row.voucherId.longValue() != voucherId
                || !"待复核".equals(row.status) || row.submissionVersion == null) {
                throw new IllegalStateException("跨企待复核凭证读取事实不一致");
            }
            CrossVoucherReviewResponse result = crossReviewProjection(row, fixedTableResponses(scope, List.of(row)).get(0));
            proof.bindVoucherRead(new CrossVoucherReviewReadIntent(proof, voucherId));
            return result;
        }
    }

    private CrossVoucherReviewResponse crossReviewProjection(VoucherCoreRow.Voucher row, VoucherResponse source) {
        if (row.voucherId == null || row.voucherId.longValue() != source.voucherId()
            || row.submissionVersion == null || !"待复核".equals(source.status())) {
            throw new IllegalStateException("跨企凭证投影来源不一致");
        }
        List<CrossVoucherReviewEntry> entries = source.entries() == null ? null : source.entries().stream()
            .map(entry -> new CrossVoucherReviewEntry(entry.lineNo(), entry.subjectCode(), entry.subjectName(),
                entry.summary(), entry.debitAmount(), entry.creditAmount(), entry.auxiliaries(), entry.cashFlowItemKey()))
            .toList();
        return new CrossVoucherReviewResponse(source.voucherId(), source.tenantCode(), source.year(), source.month(),
            source.voucherType(), source.internalNo(), source.voucherDate(), source.summary(), source.status(),
            row.submissionVersion, source.totalDebit(), source.totalCredit(), entries);
    }
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY,
        isolation = Isolation.READ_COMMITTED)
    public List<VoucherResponse> listForScheduled(ScheduledTaskScope task, int year, Integer month) {
        if (task == null || tenantTableRouteService == null || voucherCoreMapper == null || month == null
            || year < 1 || month < 1 || month > 12) {
            throw new IllegalArgumentException("系统任务凭证候选查询条件不完整");
        }
        task.checkCurrentAction();
        if (!java.time.YearMonth.of(year, month).equals(task.getPeriod())) {
            throw new IllegalArgumentException("系统任务凭证候选查询期间不一致");
        }
        try (VoucherBusinessScope scope = tenantTableRouteService.currentScheduledVoucherCandidateRead(task)) {
            requireRequestedTenant(task.getTenantCode(), scope.getTenantCode());
            return fixedTableResponses(scope, voucherCoreMapper.findVoucherRows(scope, year, month));
        }
    }

    @Autowired(required = false)
    void setVoucherSourceTraceProvider(VoucherSourceTraceProvider provider) {
        this.voucherSourceTraceProvider = provider;
    }

    void setVoucherCoreMapper(VoucherCoreMapper mapper) {
        this.voucherCoreMapper = mapper;
    }

    @Autowired
    void setVoucherSourceSession(SqlSessionTemplate sessions, TenantVoucherAuditWriter writer,
            VoucherCoreMapper registeredMapper, VoucherEntryTemplateVersionMapper registeredVersions,
            VoucherEntryTemplateSnapshotMapper registeredSnapshots, VoucherOperationHistoryMapper registeredOperations) {
        writer.requireSourceSession(sessions);
        this.voucherSessions = Objects.requireNonNull(sessions);
        // Spring先初始化Mapper Bean，再从已核实的主会话取得同一Mapper。
        Objects.requireNonNull(registeredMapper);
        Objects.requireNonNull(registeredVersions);
        Objects.requireNonNull(registeredSnapshots);
        Objects.requireNonNull(registeredOperations);
        this.voucherCoreMapper = sessions.getMapper(VoucherCoreMapper.class);
        this.entryTemplateVersions = sessions.getMapper(VoucherEntryTemplateVersionMapper.class);
        this.entryTemplateSnapshots = sessions.getMapper(VoucherEntryTemplateSnapshotMapper.class);
        this.voucherOperationHistory = sessions.getMapper(VoucherOperationHistoryMapper.class);
        this.voucherAuditWriter = Objects.requireNonNull(writer);
    }

    @Autowired
    void setVoucherConfigurationAuditWriter(TenantBusinessAuditWriter writer) {
        this.voucherConfigurationAuditWriter = Objects.requireNonNull(writer);
    }

    @Autowired
    void setVoucherFieldPermissions(com.fms.auth.CurrentTenantFieldPermissionReader reader) {
        this.voucherFieldPermissions = Objects.requireNonNull(reader);
    }

    @Autowired
    void setResponseJson(ObjectMapper mapper) {
        this.responseJson = Objects.requireNonNull(mapper);
    }

    @Autowired
    void setVoucherImportBatches(BusinessImportBatchStore batches) {
        this.voucherImportBatches = batches;
    }

    @Autowired
    void setVoucherAttachments(VoucherAttachmentService attachments) {
        this.voucherAttachments = attachments;
    }
    @Autowired
    void setExternalVoucherAuditWriter(TenantExternalVoucherAuditWriter writer) {
        this.externalVoucherAuditWriter = writer;
    }

    @Autowired
    void setTenantTableRouteService(TenantTableRouteService routes) {
        this.tenantTableRouteService = routes;
    }

    @Autowired
    void setSystemTaskAuditWriter(TenantSystemTaskAuditWriter writer) {
        this.systemTaskAuditWriter = writer;
    }

    @Autowired
    void setAuxiliaryService(AuxiliaryService auxiliaryService) {
        this.auxiliaryService = auxiliaryService;
        this.voucherAuxiliaries = new VoucherAuxiliaryValidator(subjectService, auxiliaryService);
    }

    @Autowired
    void setTransactionManager(PlatformTransactionManager transactionManager) {
        this.voucherItemTransaction = requiredTransaction(transactionManager);
        this.voucherHistoryTransaction = requiredTransaction(transactionManager);
    }

    @Autowired
    void setVoucherHistoryArchiveReader(AuditHistoryArchiveReader archiveReader) {
        this.voucherHistoryArchives = archiveReader;
    }

    @Autowired
    void setVoucherTransactions(com.fms.auth.PrimaryTransactionContexts voucherTransactions) {
        this.voucherTransactions = voucherTransactions;
    }

    @Autowired
    void setVoucherArchivePrefetcher(PlatformCreationArchivePrefetcher prefetcher) {
        voucherArchivePrefetcher = Objects.requireNonNull(prefetcher);
    }

    /**
     * 外部单据可携带跨科目的维度集合；只把当前科目实际适用的维度交给凭证校验，
     * 避免一个映射规则中的维度被错误套用到不需要该维度的科目。
     */
    public List<VoucherEntryAuxiliaryRequest> filterExternalAuxiliaries(
        String tenantCode,
        int year,
        String subjectCode,
        List<VoucherEntryAuxiliaryRequest> selections
    ) {
        if (selections == null || selections.isEmpty()) {
            return List.of();
        }
        String versionCode = subjectService.tree(tenantCode, year).versionCode();
        List<String> allowedDimCodes = applicableVoucherRules(tenantCode, versionCode, subjectCode).stream()
            .flatMap(rule -> rule.dimTypes().stream())
            .map(dimType -> findAuxiliaryType(tenantCode, dimType).dimCode())
            .distinct()
            .toList();
        return selections.stream()
            .filter(selection -> selection != null && selection.dimCode() != null)
            .filter(selection -> allowedDimCodes.contains(selection.dimCode().trim()))
            .toList();
    }

    public List<VoucherEntryAuxiliaryRequest> filterExternalAuxiliaries(AccountingBusinessReadScope scope,
        String subjectCode, List<VoucherEntryAuxiliaryRequest> selections) {
        if (scope == null) throw new TenantLifecycleFenceException("外部凭证辅助核算缺少当前读取范围");
        if (selections == null || selections.isEmpty()) return List.of();
        var allowedDimCodes = voucherAuxiliaries.businessVoucherRequirements(scope, subjectService.findBusinessSubject(scope, subjectCode)).keySet();
        return selections.stream()
            .filter(selection -> selection != null && selection.dimCode() != null)
            .filter(selection -> allowedDimCodes.contains(selection.dimCode().trim()))
            .toList();
    }

    /**
     * Read-only voucher projection for an authenticated external API principal.
     * Tenant and query permission checks are enforced by the external API layer;
     * this method deliberately contains no mutation or internal-user context switch.
     */
    public List<VoucherResponse> listForExternal(String tenantCode, int year, Integer month) {
        if (voucherCoreMapper != null || tenantTableRouteService != null) {
            throw new IllegalStateException("外部凭证读取必须使用可信会计业务读取作用域");
        }
        return vouchersForRange(tenantCode, year, month).stream()
            .map(this::responseWithSourceTrace)
            .toList();
    }

    public List<VoucherResponse> listForExternal(ExternalAccountingBusinessReadScope scope,
        int year, Integer month) {
        if (voucherCoreMapper == null) throw new IllegalStateException("凭证固定读取Mapper未初始化");
        List<VoucherCoreRow.Voucher> rows = voucherCoreMapper.findExternalVoucherRows(scope, year, month);
        return fixedTableResponses(scope, rows);
    }

    public List<VoucherResponse> listForLedger(AccountingBusinessReadScope scope, int year, int throughMonth, boolean includeUnposted) {
        return readLedgerSource(scope, year, throughMonth, includeUnposted).vouchers();
    }

    /** 07本企业原凭证范围的分批读取结果；计数与末键不替代09完整覆盖／不可变版本证明。 */
    public record LedgerSource(List<VoucherResponse> vouchers, LedgerSourceFacts facts, LedgerSourceEnumeration enumeration) {
        public LedgerSource { vouchers = List.copyOf(vouchers); }
    }
    /** 摘要保留所选原列，包括原期间绑定、提交版本和数组位置，不用页面DTO代替原事实。 */
    public record LedgerSourceFacts(List<VoucherCoreRow.Voucher> vouchers, List<VoucherCoreRow.Entry> entries,
        List<VoucherCoreRow.EntryAuxiliary> auxiliaries, List<VoucherCoreRow.EntryCombination> combinations) {
        public LedgerSourceFacts {
            vouchers = List.copyOf(vouchers); entries = List.copyOf(entries); auxiliaries = List.copyOf(auxiliaries);
            combinations = List.copyOf(combinations);
        }
    }
    public record LedgerSourceEnumeration(long voucherCount, long entryCount, long auxiliaryComponentCount, long combinationFactCount,
        String lastVoucherId, String lastEntryKey, String lastAuxiliaryKey, String lastCombinationKey) { }

    public LedgerSource readLedgerSource(AccountingBusinessReadScope scope, int year, int throughMonth, boolean includeUnposted) {
        return readLedgerSource(scope, year, throughMonth, includeUnposted, null);
    }

    public LedgerSource readLedgerSource(AccountingBusinessReadScope scope, int year, int throughMonth, boolean includeUnposted,
        java.time.LocalDate throughDate) {
        return readLedgerSource(scope, year, throughMonth, includeUnposted, throughDate, null);
    }

    public LedgerSource readLedgerSource(AccountingBusinessReadScope scope, int year, int throughMonth, boolean includeUnposted,
        java.time.LocalDate throughDate, Long creatorUserId) {
        if (voucherCoreMapper == null) throw new IllegalStateException("凭证固定读取Mapper未初始化");
        if (creatorUserId != null && creatorUserId <= 0) throw new IllegalArgumentException("账簿制单人来源无效");
        var rows = voucherCoreMapper.findLedgerVoucherRows(scope, year, throughMonth, includeUnposted, throughDate, creatorUserId);
        if (rows == null || rows.stream().anyMatch(row -> row == null || !Integer.valueOf(1).equals(row.ledgerPeriodMatches))) {
            throw new BusinessException(409104, "账簿凭证与其原会计期间不一致", HttpStatus.CONFLICT);
        }
        if (rows.stream().anyMatch(row -> row.versionCode == null || row.versionCode.isBlank())) {
            throw new BusinessException(409104, "账簿凭证缺少原年度科目版本", HttpStatus.CONFLICT);
        }
        return ledgerSourceResponses(scope, rows);
    }

    public List<VoucherResponse> listForReport(ReportReadScope scope, int year) {
        if (scope == null || voucherCoreMapper == null) throw new IllegalStateException("报表凭证读取依赖未初始化");
        List<VoucherCoreRow.Voucher> vouchers = voucherCoreMapper.findReportVoucherRows(scope, year, null);
        List<Long> voucherIds = vouchers.stream().map(voucher -> voucher.voucherId).toList();
        return fixedTableResponses(scope.getTenantCode(), vouchers,
            voucherCoreMapper.findReportEntryRows(scope, voucherIds), List.of(), List.of());
    }

    public List<VoucherResponse> listForReport(ReportWriteScope scope, int year) {
        if (scope == null || voucherCoreMapper == null) throw new IllegalStateException("报表凭证读取依赖未初始化");
        List<VoucherCoreRow.Voucher> vouchers = voucherCoreMapper.findReportVoucherRows(scope, year, null);
        List<Long> voucherIds = vouchers.stream().map(voucher -> voucher.voucherId).toList();
        return fixedTableResponses(scope.getTenantCode(), vouchers,
            voucherCoreMapper.findReportEntryRows(scope, voucherIds), List.of(), List.of());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherResponse detailForPrinting(PrintUseScope scope, long voucherId) {
        return sourceForPrinting(scope, voucherId).voucher();
    }

    /** 打印身份取凭证头留存的原值；在同一事务锁住主档，避免凭证编辑后将旧头与新分录拼成一份输出。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherPrintSource sourceForPrinting(PrintUseScope scope, long voucherId) {
        if (scope == null || voucherCoreMapper == null || tenantTableRouteService == null
            || voucherFieldPermissions == null || voucherSessions == null) {
            throw new IllegalStateException("凭证打印固定读取未初始化");
        }
        try (VoucherBusinessScope printFields = tenantTableRouteService.currentVoucherBusiness(
                scope.getTenantCode(), VoucherBusinessAction.VOUCHER_PRINT)) {
            if (!printFields.getTenantId().equals(scope.getTenantId())) {
                throw new IllegalStateException("凭证打印范围与字段来源企业不一致");
            }
            var header = voucherFieldPermissions.readCurrentVoucherPrintFieldFacts(printFields,
                VoucherAuditFieldCatalog.VOUCHER, voucherSessions);
            var facts = voucherFieldPermissions.readCurrentVoucherPrintFieldFacts(printFields, voucherSessions);
            if (!header.grant().equals(facts.grant())) throw new IllegalStateException("凭证打印动作角色事实不一致");
            VoucherCoreRow.Voucher voucher = voucherCoreMapper.findPrintVoucherRow(scope, voucherId)
                .orElseThrow(() -> new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND));
            Set<Long> roles = applicableVoucherRoles(facts.grant(), permissionService.currentPrincipal(), voucher.creatorUserId);
            if (roles.isEmpty()) throw new BusinessException(3001, "无权打印此凭证", HttpStatus.FORBIDDEN);
            if (voucher.status == null || !Set.of("草稿", "待复核", "已审核", "已记账").contains(voucher.status)) {
                throw new BusinessException(2402, "当前凭证状态不允许打印", HttpStatus.BAD_REQUEST);
            }
            String resource = VoucherAuditFieldCatalog.ENTRY;
            var fields = RoleFieldPermissionPolicy.resolve(resource, roles,
                VoucherAuditFieldCatalog.configurableSensitiveFields(resource), facts.rules());
            // 分录和凭证合计分别受字段规则保护，逐张只用对本凭证有打印范围的角色判定。
            var totals = RoleFieldPermissionPolicy.resolve(VoucherAuditFieldCatalog.VOUCHER, roles,
                VoucherAuditFieldCatalog.configurableSensitiveFields(VoucherAuditFieldCatalog.VOUCHER), header.rules());
            if (fields.levels().values().stream().anyMatch(level -> !level.canReadPlain())
                || totals.levels().values().stream().anyMatch(level -> !level.canReadPlain())) {
                throw new BusinessException(3001, "无权读取打印所需的凭证金额", HttpStatus.FORBIDDEN);
            }
            List<VoucherCoreRow.Entry> entries = voucherCoreMapper.findPrintEntryRows(scope, voucherId);
            List<Long> entryIds = entries.stream().map(entry -> entry.entryId).toList();
            VoucherResponse result = fixedTableResponses(scope.getTenantCode(), List.of(voucher), entries,
                voucherCoreMapper.findPrintEntryAuxiliaryRows(scope, entryIds),
                voucherCoreMapper.findPrintEntrySourceLineRows(scope, entryIds)).get(0);
            printFields.requireFieldReadSession(voucherSessions, VoucherBusinessAction.VOUCHER_PRINT);
            scope.checkCurrentAction();
            return new VoucherPrintSource(result, voucher);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherResponse detail(long voucherId) {
        if (tenantTableRouteService == null) {
            VoucherRecord current = voucher(voucherId);
            ensureCrossTenantReviewStatus(current, "访问");
            return responseWithSourceTrace(current);
        }
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        String tenantCode = principal == null ? null : principal.tenantCode();
        if (principal != null && principal.isCrossTenant()) {
            throw new IllegalStateException("跨企凭证读取须经原授权和同事务审计入口");
        }
        ensureCurrentTenant(tenantCode);
        try (VoucherBusinessScope scope = tenantTableRouteService.currentVoucherBusiness(
            tenantCode, VoucherBusinessAction.VOUCHER_VIEW)) {
            VoucherCoreRow.Voucher row = voucherCoreMapper.findVoucherRow(scope, voucherId)
                .orElseThrow(() -> new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND));
            VoucherResponse response = fixedTableResponses(scope, List.of(row)).get(0);
            ensureCrossTenantReviewStatus(response.status(), "访问");
            return responseWithSourceTrace(tenantCode, voucherId, response);
        }
    }

    private List<VoucherResponse> fixedTableResponses(VoucherBusinessScope scope,
        List<VoucherCoreRow.Voucher> vouchers) {
        List<Long> voucherIds = vouchers.stream().map(voucher -> voucher.voucherId).toList();
        List<VoucherCoreRow.Entry> entries = voucherCoreMapper.findEntryRows(scope, voucherIds);
        List<Long> entryIds = entries.stream().map(entry -> entry.entryId).toList();
        return fixedTableResponses(scope.getTenantCode(), vouchers, entries,
            voucherCoreMapper.findEntryAuxiliaryRows(scope, entryIds),
            voucherCoreMapper.findEntrySourceLineRows(scope, entryIds));
    }

    private List<VoucherResponse> fixedTableResponses(CrossTenantVoucherReadScope scope,
        List<VoucherCoreRow.Voucher> vouchers) {
        List<Long> voucherIds = vouchers.stream().map(voucher -> voucher.voucherId).toList();
        List<VoucherCoreRow.Entry> entries = voucherCoreMapper.findCrossTenantEntryRows(scope, voucherIds);
        List<Long> entryIds = entries.stream().map(entry -> entry.entryId).toList();
        return fixedTableResponses(scope.getTenantCode(), vouchers, entries,
            voucherCoreMapper.findCrossTenantEntryAuxiliaryRows(scope, entryIds),
            voucherCoreMapper.findCrossTenantEntrySourceLineRows(scope, entryIds));
    }

    private List<VoucherResponse> fixedTableResponses(ExternalAccountingBusinessReadScope scope,
        List<VoucherCoreRow.Voucher> vouchers) {
        List<Long> voucherIds = vouchers.stream().map(voucher -> voucher.voucherId).toList();
        List<VoucherCoreRow.Entry> entries = voucherCoreMapper.findExternalEntryRows(scope, voucherIds);
        List<Long> entryIds = entries.stream().map(entry -> entry.entryId).toList();
        return fixedTableResponses(scope.getTenantCode(), vouchers, entries,
            voucherCoreMapper.findExternalEntryAuxiliaryRows(scope, entryIds),
            voucherCoreMapper.findExternalEntrySourceLineRows(scope, entryIds));
    }

    private LedgerSource ledgerSourceResponses(AccountingBusinessReadScope scope,
        List<VoucherCoreRow.Voucher> vouchers) {
        List<Long> voucherIds = vouchers.stream().map(voucher -> voucher.voucherId).toList();
        List<VoucherCoreRow.Entry> entries = voucherCoreMapper.findLedgerEntryRows(scope, voucherIds);
        List<Long> entryIds = entries.stream().map(entry -> entry.entryId).toList();
        var auxiliaries = voucherCoreMapper.findLedgerEntryAuxiliaryRows(scope, entryIds);
        var combinations = voucherCoreMapper.findEntryCombinationRows(scope, entryIds);
        var responses = fixedTableResponses(scope.getTenantCode(), vouchers, entries, auxiliaries, List.of(), true, combinations);
        var lastEntry = entries.isEmpty() ? null : entries.get(entries.size() - 1);
        var lastAuxiliary = auxiliaries.isEmpty() ? null : auxiliaries.get(auxiliaries.size() - 1);
        var lastCombination = combinations.isEmpty() ? null : combinations.getLast();
        return new LedgerSource(responses, new LedgerSourceFacts(vouchers, entries, auxiliaries, combinations),
            new LedgerSourceEnumeration(vouchers.size(), entries.size(), auxiliaries.size(), combinations.size(),
            vouchers.isEmpty() ? null : vouchers.get(vouchers.size() - 1).voucherId.toString(),
            lastEntry == null ? null : lastEntry.voucherId + ":" + lastEntry.entryOrdinal + ":" + lastEntry.entryId,
            lastAuxiliary == null ? null : lastAuxiliary.entryId + ":" + lastAuxiliary.auxiliaryOrdinal,
            lastCombination == null ? null : lastCombination.entryId + ":" + lastCombination.combinationOrdinal + ":"
                + Objects.toString(lastCombination.dimTypeId, "")));
    }

    private List<VoucherResponse> fixedTableResponses(String tenantCode, List<VoucherCoreRow.Voucher> vouchers,
        List<VoucherCoreRow.Entry> entries, List<VoucherCoreRow.EntryAuxiliary> auxiliaryRows,
        List<VoucherCoreRow.EntrySourceLine> sourceLineRows) {
        return fixedTableResponses(tenantCode, vouchers, entries, auxiliaryRows, sourceLineRows, false);
    }

    private List<VoucherResponse> fixedTableResponses(String tenantCode, List<VoucherCoreRow.Voucher> vouchers,
        List<VoucherCoreRow.Entry> entries, List<VoucherCoreRow.EntryAuxiliary> auxiliaryRows,
        List<VoucherCoreRow.EntrySourceLine> sourceLineRows, boolean preserveAuxiliaryNull) {
        return fixedTableResponses(tenantCode, vouchers, entries, auxiliaryRows, sourceLineRows, preserveAuxiliaryNull, List.of());
    }

    private List<VoucherResponse> fixedTableResponses(String tenantCode, List<VoucherCoreRow.Voucher> vouchers,
        List<VoucherCoreRow.Entry> entries, List<VoucherCoreRow.EntryAuxiliary> auxiliaryRows,
        List<VoucherCoreRow.EntrySourceLine> sourceLineRows, boolean preserveAuxiliaryNull,
        List<VoucherCoreRow.EntryCombination> combinationRows) {
        List<Long> voucherIds = vouchers.stream().map(voucher -> voucher.voucherId).toList();
        Set<Long> selectedVoucherIds = Set.copyOf(voucherIds);
        Map<Long, List<VoucherCoreRow.Entry>> entriesByVoucher = new LinkedHashMap<>();
        for (VoucherCoreRow.Entry entry : entries) {
            if (entry.voucherId == null || !selectedVoucherIds.contains(entry.voucherId)) {
                throw new IllegalStateException("凭证分录未归属当前选中的凭证");
            }
            entriesByVoucher.computeIfAbsent(entry.voucherId, ignored -> new ArrayList<>()).add(entry);
        }
        List<Long> entryIds = entries.stream().map(entry -> entry.entryId).toList();
        Set<Long> selectedEntryIds = Set.copyOf(entryIds);
        Map<Long, List<VoucherCoreRow.EntryCombination>> combinationsByEntry = new LinkedHashMap<>();
        for (var combination : combinationRows) {
            if (!selectedEntryIds.contains(combination.entryId)) {
                throw new IllegalStateException("凭证组合未归属当前选中的分录");
            }
            combinationsByEntry.computeIfAbsent(combination.entryId, ignored -> new ArrayList<>()).add(combination);
        }
        Map<Long, List<VoucherEntryAuxiliaryRecord>> auxiliariesByEntry = new LinkedHashMap<>();
        for (VoucherCoreRow.EntryAuxiliary auxiliary : auxiliaryRows) {
            if (auxiliary.entryId == null || !selectedEntryIds.contains(auxiliary.entryId)) {
                throw new IllegalStateException("凭证辅助项未归属当前选中的分录");
            }
            auxiliariesByEntry.computeIfAbsent(auxiliary.entryId, ignored -> new ArrayList<>())
                .add(new VoucherEntryAuxiliaryRecord(auxiliary.dimCode, auxiliary.dimName,
                    auxiliary.valueCode, auxiliary.valueName));
        }
        Map<Long, List<String>> sourceLinesByEntry = new LinkedHashMap<>();
        for (VoucherCoreRow.EntrySourceLine sourceLine : sourceLineRows) {
            if (sourceLine.entryId == null || !selectedEntryIds.contains(sourceLine.entryId)) {
                throw new IllegalStateException("凭证来源行未归属当前选中的分录");
            }
            sourceLinesByEntry.computeIfAbsent(sourceLine.entryId, ignored -> new ArrayList<>())
                .add(sourceLine.sourceLineNo);
        }
        return vouchers.stream().map(voucher -> {
            List<VoucherCoreRow.Entry> rawEntries = entriesByVoucher.getOrDefault(voucher.voucherId, List.of());
            boolean entriesAreNull = storedFlag(voucher.entriesIsNull, "entries_is_null");
            if (entriesAreNull && !rawEntries.isEmpty()) {
                throw new IllegalStateException("凭证分录NULL标志与子行不一致");
            }
            List<VoucherEntryRecord> voucherEntries = rawEntries.stream().map(entry -> {
                List<VoucherEntryAuxiliaryRecord> auxiliaries = auxiliariesByEntry
                    .getOrDefault(entry.entryId, List.of());
                List<String> sourceLines = sourceLinesByEntry.getOrDefault(entry.entryId, List.of());
                boolean auxiliariesAreNull = storedFlag(entry.auxiliariesIsNull, "auxiliaries_is_null");
                boolean sourceLinesAreNull = storedFlag(entry.sourceLineNosIsNull, "source_line_nos_is_null");
                if ((auxiliariesAreNull && !auxiliaries.isEmpty()) || (sourceLinesAreNull && !sourceLines.isEmpty())) {
                    throw new IllegalStateException("凭证分录子数组NULL标志与子行不一致");
                }
                var combinations = readEntryCombinations(entry, combinationsByEntry.get(entry.entryId));
                if (combinations != null && !auxiliariesAreNull) {
                    throw new IllegalStateException("凭证分录同时持有旧辅助明细及正式组合");
                }
                return new VoucherEntryRecord(
                    entry.entryId, entry.voucherId, entry.lineNo, entry.subjectCode, entry.subjectName,
                    entry.summary, entry.debitAmount, entry.creditAmount,
                    auxiliariesAreNull ? null : auxiliaries,
                    entry.cashFlowItemKey, entry.sourceLineNo, entry.sourceAggregationKey,
                    entry.sourceRuleEntrySequence,
                    sourceLinesAreNull ? null : sourceLines, combinations
                );
            }).toList();
            BigDecimal totalDebit = BigDecimal.ZERO;
            BigDecimal totalCredit = BigDecimal.ZERO;
            for (VoucherEntryRecord entry : voucherEntries) {
                if (entry.debitAmount() == null || entry.creditAmount() == null) {
                    throw new IllegalStateException("凭证分录借方或贷方金额缺失，无法计算凭证合计");
                }
                totalDebit = totalDebit.add(entry.debitAmount());
                totalCredit = totalCredit.add(entry.creditAmount());
            }
            List<VoucherEntryResponse> entryResponses = entriesAreNull
                ? null : voucherEntries.stream().map(entry -> entry.toResponse(preserveAuxiliaryNull)).toList();
            return new VoucherResponse(voucher.voucherId, tenantCode, voucher.year, voucher.month,
                voucher.versionCode, voucher.voucherType, voucher.internalNo, voucher.formalNo,
                voucher.voucherDate, voucher.summary, voucher.source, voucher.sourceNo, voucher.sourceVersion,
                null, null, voucher.status, totalDebit, totalCredit, entryResponses, voucher.businessNo, voucher.voucherTypeId,
                voucher.sequenceNo, null, voucher.requireAttachmentCount());
        }).toList();
    }

    public java.math.BigDecimal postedBalance(String tenantCode, int year, String subjectCode) {
        if (voucherCoreMapper != null || tenantTableRouteService != null) {
            throw new IllegalStateException("凭证余额读取必须使用可信资金读取作用域");
        }
        return voucherRepository.findByTenant(tenantCode).stream()
            .filter(record -> record.year() == year)
            .filter(record -> "已记账".equals(record.status()))
            .flatMap(record -> record.entries().stream())
            .filter(entry -> entry.subjectCode().equals(subjectCode))
            .map(entry -> entry.debitAmount().subtract(entry.creditAmount()))
            .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add);
    }

    public java.math.BigDecimal postedBalanceForFundBusiness(FundBusinessScope scope, int year, String subjectCode) {
        BigDecimal balance = voucherCoreMapper.postedBalanceForFundBusiness(scope, year, subjectCode);
        if (balance == null) {
            throw new IllegalStateException("已记账凭证分录借方或贷方金额缺失，无法计算余额");
        }
        return balance;
    }

    public VoucherCoreRow.BusinessReference findAssetBusinessVoucherReference(AssetBusinessScope scope,
        long voucherId) {
        if (voucherCoreMapper == null) throw new IllegalStateException("凭证固定读取Mapper未初始化");
        return voucherCoreMapper.findAssetBusinessVoucherReference(scope, voucherId)
            .map(VoucherService::requireBusinessReference)
            .orElseThrow(() -> new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND));
    }

    public VoucherCoreRow.BusinessReference findFundBusinessVoucherStatus(FundBusinessScope scope,
        long voucherId) {
        if (voucherCoreMapper == null) throw new IllegalStateException("凭证固定读取Mapper未初始化");
        return voucherCoreMapper.findFundBusinessVoucherStatus(scope, voucherId)
            .map(VoucherService::requireBusinessReference)
            .orElseThrow(() -> new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND));
    }

    public VoucherCoreRow.BusinessReference findFundBusinessVoucherForLink(FundBusinessScope scope,
        long voucherId) {
        if (voucherCoreMapper == null) throw new IllegalStateException("凭证固定读取Mapper未初始化");
        return voucherCoreMapper.findFundBusinessVoucherForLink(scope, voucherId)
            .map(VoucherService::requireBusinessReferenceTotals)
            .orElseThrow(() -> new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND));
    }

    public List<VoucherCoreRow.BusinessReference> findFundBusinessVoucherCandidates(FundBusinessScope scope,
        int year, int month) {
        if (voucherCoreMapper == null) throw new IllegalStateException("凭证固定读取Mapper未初始化");
        return voucherCoreMapper.findFundBusinessVoucherCandidates(scope, year, month).stream()
            .map(VoucherService::requireBusinessReferenceTotals)
            .toList();
    }

    private static VoucherCoreRow.BusinessReference requireBusinessReference(
        VoucherCoreRow.BusinessReference row) {
        if (row == null || row.voucherId == null || row.voucherId <= 0 || row.year == null || row.year < 1
            || row.month == null || row.month < 1 || row.month > 12 || row.internalNo == null
            || row.internalNo.isBlank() || row.voucherDate == null || row.status == null || row.status.isBlank()) {
            throw new IllegalStateException("关联凭证核心事实不完整");
        }
        return row;
    }

    private static VoucherCoreRow.BusinessReference requireBusinessReferenceTotals(
        VoucherCoreRow.BusinessReference row) {
        requireBusinessReference(row);
        if (row.entriesIsNull == null || (row.entriesIsNull != 0 && row.entriesIsNull != 1)
            || row.entryCount == null || row.entryCount < 0
            || (row.entriesIsNull == 1 && row.entryCount != 0)
            || row.totalDebit == null || row.totalCredit == null) {
            throw new IllegalStateException("凭证分录金额或NULL标志缺失，无法核对金额");
        }
        return row;
    }

    public List<CashFlowVoucherEntryResponse> postedCashFlowEntries(String tenantCode, int year, int month) {
        if (voucherCoreMapper != null || tenantTableRouteService != null) {
            throw new IllegalStateException("报表凭证读取必须使用可信报表读取作用域");
        }
        return voucherRepository.findByTenantAndPeriod(tenantCode, year, month).stream()
            .filter(record -> "已记账".equals(record.status()))
            .flatMap(record -> record.entries().stream())
            .filter(entry -> entry.cashFlowItemKey() != null && !entry.cashFlowItemKey().isBlank())
            .map(entry -> new CashFlowVoucherEntryResponse(
                entry.cashFlowItemKey(),
                entry.debitAmount().add(entry.creditAmount())
            ))
            .toList();
    }

    public List<CashFlowVoucherEntryResponse> postedCashFlowEntries(ReportReadScope scope, int year, int month) {
        if (voucherCoreMapper == null) throw new IllegalStateException("凭证固定读取Mapper未初始化");
        return cashFlowResponses(voucherCoreMapper.postedCashFlowEntries(scope, year, month));
    }

    public List<CashFlowVoucherEntryResponse> postedCashFlowEntries(ReportWriteScope scope, int year, int month) {
        if (voucherCoreMapper == null) throw new IllegalStateException("凭证固定读取Mapper未初始化");
        return cashFlowResponses(voucherCoreMapper.postedCashFlowEntries(scope, year, month));
    }

    private List<CashFlowVoucherEntryResponse> cashFlowResponses(List<VoucherCoreRow.CashFlowEntry> entries) {
        return entries.stream()
            .filter(entry -> entry.cashFlowItemKey != null && !entry.cashFlowItemKey.isBlank())
            .map(entry -> {
                if (entry.debitAmount == null || entry.creditAmount == null) {
                    throw new IllegalStateException("已记账凭证分录借方或贷方金额缺失，无法读取现金流量");
                }
                return new CashFlowVoucherEntryResponse(entry.cashFlowItemKey,
                    entry.debitAmount.add(entry.creditAmount));
            })
            .toList();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherResponse create(VoucherCreateRequest request) {
        return createDraft(request, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherResponse createManualDraft(VoucherController.ManualDraftCreation creation) {
        if (creation == null || !creation.matchesPrincipal(permissionService.currentPrincipal())) {
            throw new BusinessException(3001, "手工制单请求主体不可核实", HttpStatus.FORBIDDEN);
        }
        VoucherCreateRequest request = creation.request();
        if (request.sourceVersion() != null || (request.source() != null && !request.source().isBlank()
            && !Set.of("手工录入", "手动录入").contains(request.source().trim()))) {
            throw new BusinessException(4001, "手工凭证只能从普通制单入口登记手工来源", HttpStatus.BAD_REQUEST);
        }
        requireManualDraftEntries(request);
        requireManualDraftAmountPrecision(null, request.entries());
        requireOrdinaryVoucherStorageDate(request.voucherDate());
        return createDraft(request, creation);
    }

    private VoucherResponse createDraft(VoucherCreateRequest request, VoucherController.ManualDraftCreation manualCreation) {
        ensureCurrentTenant(request.tenantCode());
        if (request.entryTemplateRef() != null && (manualCreation == null || tenantTableRouteService == null)) {
            throw entryTemplateApplicationConflict();
        }
        lifecycleWriteGuard.lockForExclusiveEnabledTenant(request.tenantCode());
        return createInternal(request, currentOperator(), true, VoucherBusinessAction.VOUCHER_CREATE, manualCreation);
    }

    /** 供已完成外部 API 鉴权的单据推送调用；外部系统不继承内部用户权限。 */
    @Transactional
    public VoucherResponse createFromExternal(VoucherCreateRequest request, String createdBy) {
        lifecycleWriteGuard.lockForEnabledTenant(request.tenantCode());
        return createFromExternal(request, createdBy, true);
    }

    /** 已记账外部更新的新版凭证仍先保留为草稿，遵循红冲+新版草稿冲突规则。 */
    @Transactional
    public VoucherResponse createDraftFromExternal(VoucherCreateRequest request, String createdBy) {
        lifecycleWriteGuard.lockForEnabledTenant(request.tenantCode());
        return createFromExternal(request, createdBy, false);
    }

    /** 生产外部单据创建只通过命令服务签发的凭证写目标写固定表并追加同事务审计。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherResponse createFromExternal(VoucherCreateRequest request, String createdBy,
        VoucherWriteTarget target) {
        return createExternalFixedVoucher(request, createdBy, target, true);
    }

    /** 已记账更新的替代草稿沿用外部单据当前关联目标单独留审计。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherResponse createDraftFromExternal(VoucherCreateRequest request, String createdBy,
        VoucherWriteTarget target) {
        return createExternalFixedVoucher(request, createdBy, target, false);
    }

    private VoucherResponse createExternalFixedVoucher(VoucherCreateRequest request, String createdBy,
        VoucherWriteTarget target, boolean submit) {
        requireExternalWriteDependencies(target);
        target.requireCurrent();
        validateRequestPeriod(request);
        validateVoucherDate(request);
        validateEntryCount(request.entries());
        ExternalVoucherWriteScope scope = tenantTableRouteService.currentExternalDocumentVoucherWrite(target);
        boolean auditDeferred = false;
        try {
            scope.requireAuditSession(voucherSessions);
            requireRequestedTenant(request.tenantCode(), scope.getTenantCode());
            periodService.ensureAccountingMutationAllowed(scope, request.year(), request.month(),
                submit ? "外部新增凭证" : "外部创建替代凭证");
            VoucherRecord draft;
            try (AccountingBusinessReadScope readScope = tenantTableRouteService.currentVoucherValidationRead(
                scope, request.year())) {
                String versionCode = resolveVersionCode(request, readScope);
                List<VoucherEntryRecord> entries = buildEntries(request, versionCode, 0, false, false, readScope);
                validateBalance(entries);
                draft = new VoucherRecord(0, request.tenantCode(), request.year(), request.month(),
                    versionCode, request.voucherType().trim(), "", "", request.voucherDate(), request.normalizedSummary(),
                    request.source() == null || request.source().isBlank() ? "外部单据" : request.source().trim(),
                    request.sourceNo() == null ? "" : request.sourceNo().trim(), request.sourceVersion(), "草稿",
                    createdBy, "", "", LocalDateTime.now(), null, null, entries);
            }
            var pending = externalVoucherAuditWriter.begin(scope, target);
            VoucherRecord saved = persistVoucher(scope,
                bindVoucherType(scope, draft, request.voucherTypeId())
                    .withInternalNo(internalNo(scope, request.tenantCode(), request.year(), request.month())),
                true, true, scope.auditIdentity().operatorUserId());
            recordSummaries(scope, request.tenantCode(), request.summary(), request.entries());
            if (submit) {
                saved = persistVoucher(scope, saved.submittedForReview(), false, false);
                updateVoucherLinkStatus(scope, saved.voucherId(), "PENDING_REVIEW");
            }
            VoucherRecord actual = requirePersistedVoucher(scope, saved);
            requireExternalCreator(scope, actual.voucherId());
            if (submit) publishPendingReview(scope, target, actual);
            VoucherResponse response = actual.toResponse();
            externalVoucherAuditWriter.append(pending, new ExternalVoucherAuditIntent(scope, target,
                submit ? TenantExternalVoucherAuditWriter.Operation.CREATE
                    : TenantExternalVoucherAuditWriter.Operation.CREATE_DRAFT,
                null, null, actual, externalVoucherCreator(scope, actual.voucherId())));
            auditDeferred = true;
            return response;
        } finally {
            if (!auditDeferred) scope.close();
        }
    }

    private VoucherResponse createFromExternal(VoucherCreateRequest request, String createdBy, boolean submit) {
        VoucherResponse draft = createInternal(request, createdBy, false, VoucherBusinessAction.VOUCHER_CREATE, null);
        if (!submit) return draft;
        VoucherRecord pending = voucherRepository.find(draft.voucherId())
            .orElseThrow(() -> new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND));
        return submitPending(pending).toResponse();
    }

    public VoucherResponse detailForExternal(long voucherId, String tenantCode) {
        VoucherRecord record = voucherRepository.find(voucherId)
            .orElseThrow(() -> new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND));
        if (!record.tenantCode().equals(tenantCode)) {
            throw new BusinessException(2402, "凭证不属于当前企业", HttpStatus.FORBIDDEN);
        }
        return responseWithSourceTrace(record);
    }

    public VoucherResponse detailForExternal(VoucherReadTarget target) {
        if (target == null) throw new IllegalArgumentException("外部单据凭证读取目标无效");
        if (tenantTableRouteService == null || voucherCoreMapper == null) {
            throw new IllegalStateException("外部单据凭证固定读取未初始化");
        }
        try (ExternalDocumentVoucherReadScope scope =
                 tenantTableRouteService.currentExternalDocumentVoucherRead(target)) {
            VoucherCoreRow.Voucher voucher = voucherCoreMapper.findExternalDocumentVoucherRow(scope)
                .orElseThrow(() -> new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND));
            return fixedTableResponses(scope.getTenantCode(), List.of(voucher),
                voucherCoreMapper.findExternalDocumentEntryRows(scope),
                voucherCoreMapper.findExternalDocumentEntryAuxiliaryRows(scope),
                voucherCoreMapper.findExternalDocumentEntrySourceLineRows(scope)).get(0);
        }
    }

    private VoucherResponse responseWithSourceTrace(VoucherRecord record) {
        VoucherResponse response = record.toResponse();
        return responseWithSourceTrace(record.tenantCode(), record.voucherId(), response);
    }

    private VoucherResponse responseWithSourceTrace(String tenantCode, long voucherId, VoucherResponse response) {
        if (voucherSourceTraceProvider == null || response.sourceNo() == null || response.sourceNo().isBlank()) {
            return response;
        }
        try {
            return voucherSourceTraceProvider.find(tenantCode, voucherId)
                .map(trace -> response.withExternalTrace(trace.requestId(), trace.documentType()))
                .orElse(response);
        } catch (DataAccessException unavailable) {
            LOG.debug("凭证外部来源补充读取失败，异常类型={}", unavailable.getClass().getSimpleName());
            return response;
        }
    }

    private VoucherResponse createInternal(VoucherCreateRequest request, String createdBy, boolean fixedTableWrite,
        VoucherBusinessAction action, VoucherController.ManualDraftCreation manualCreation) {
        validateRequestPeriod(request);
        validateVoucherDate(request);
        validateEntryCount(request.entries());
        if (fixedTableWrite && tenantTableRouteService != null) {
            VoucherRecord saved = createFixedVoucher(request, createdBy, action, manualCreation);
            return action == VoucherBusinessAction.VOUCHER_CREATE ? saved.toResponse().withDraftRevision(1) : saved.toResponse();
        }
        if (manualCreation != null) requireManualVoucherLineLimit(request);
        String versionCode = resolveVersionCode(request);
        periodService.ensureAccountingMutationAllowed(request.tenantCode(), request.year(), request.month(), "新增凭证");
        long voucherId = voucherRepository.nextVoucherId();
        List<VoucherEntryRecord> entries = buildEntries(request, versionCode, voucherId, true, true);
        validateBalance(entries);
        VoucherRecord record = new VoucherRecord(
            voucherId,
            request.tenantCode(),
            request.year(),
            request.month(),
            versionCode,
            request.voucherType().trim(),
            internalNo(request.tenantCode(), request.year(), request.month()),
            "",
            request.voucherDate(),
            request.normalizedSummary(),
            request.source() == null || request.source().isBlank() ? "手工录入" : request.source().trim(),
            request.sourceNo() == null ? "" : request.sourceNo().trim(),
            request.sourceVersion(),
            "草稿",
            createdBy,
            "",
            "",
            LocalDateTime.now(),
            null,
            null,
            entries
        );
        if (manualCreation != null) record = record.withAttachmentCount(defaultAttachmentCount(request));
        VoucherRecord saved = voucherRepository.save(record);
        entries.forEach(entry -> subjectRepository.markUsed(request.tenantCode(), request.year(), versionCode, entry.subjectCode(), "凭证管理"));
        recordSummaries(request.tenantCode(), request.summary(), request.entries());
        auditService.record(request.tenantCode(), "新增凭证", "凭证", String.valueOf(saved.voucherId()), "", saved.internalNo());
        return saved.toResponse();
    }

    private VoucherRecord createFixedVoucher(VoucherCreateRequest request, String createdBy,
        VoucherBusinessAction voucherAction, VoucherController.ManualDraftCreation manualCreation) {
        AccountingBusinessAction accountingAction = accountingAction(voucherAction);
        VoucherYearBinding binding = resolveVoucherYear(request.tenantCode(), request.year(), accountingAction);
        try (AccountingBusinessReadScope readScope = tenantTableRouteService.currentAccountingBusinessRead(
            binding.route(), accountingAction, binding.year())) {
            VoucherRecord record = prepareFixedVoucher(request, createdBy, binding.year(), readScope);
            VoucherRecord draft = manualCreation == null ? record : record.withAttachmentCount(defaultAttachmentCount(request));
            var template = requireApplicableEntryTemplate(request, record.versionCode(), readScope);
            return withVoucherWriteScope(request.tenantCode(), voucherAction,
                scope -> persistFixedDraft(request, draft, binding, readScope, scope, template, manualCreation));
        }
    }

    private VoucherRecord persistFixedDraft(VoucherCreateRequest request, VoucherRecord record, VoucherYearBinding binding,
        AccountingBusinessReadScope readScope, VoucherBusinessScope scope,
        VoucherEntryTemplateSnapshotMapper.Application template, VoucherController.ManualDraftCreation manualCreation) {
        if (manualCreation != null) requireManualVoucherLineLimit(request);
        var pending = beginVoucherAudit(scope);
        VoucherRecord saved = persistCreatedVoucher(request, record, scope, pending.creatorUserId(), manualCreation);
        markVoucherReferences(binding, readScope, saved.entries());
        VoucherCoreRow.Voucher stored = voucherCoreMapper.findVoucherRow(scope, saved.voucherId()).orElseThrow();
        Integer expectedOrigin = manualCreation == null ? null : 1;
        if (requireDraftRevision(stored) != 1 || !Objects.equals(expectedOrigin, stored.manualOriginVerified)
            || !Objects.equals(saved.attachmentCount(), stored.requireAttachmentCount())) {
            throw new IllegalStateException("凭证创建来源或首版读回不符");
        }
        if (template != null) {
            scope.requireTargetOwner(new VoucherOwnerProof(null, scope, VoucherBusinessAction.VOUCHER_CREATE,
                stored.voucherId, stored.creatorUserId, false));
            entryTemplateSnapshots.recordApplication(scope, saved.voucherId(), template);
        }
        var operation = scope.getAuditAction() == VoucherBusinessAction.VOUCHER_IMPORT
            ? VoucherAuditOperation.IMPORT : VoucherAuditOperation.CREATE;
        prepareVoucherAudit(pending, scope, operation, null, saved);
        return saved;
    }

    /** 两种既有定时任务仅在本阶段真实事务内生成草稿，复用普通创建的全部业务校验。 */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY,
        isolation = Isolation.READ_COMMITTED)
    public VoucherResponse createForScheduled(ScheduledTaskScope task, VoucherCreateRequest request) {
        if (task == null || request == null || tenantTableRouteService == null || voucherCoreMapper == null
            || systemTaskAuditWriter == null || voucherSessions == null) {
            throw new IllegalStateException("系统任务凭证创建依赖不完整");
        }
        systemTaskAuditWriter.requireVoucherSourceSession(voucherSessions);
        task.checkCurrentAction();
        if (!task.getTenantCode().equals(request.tenantCode()) || task.getPeriod().getYear() != request.year()
            || task.getPeriod().getMonthValue() != request.month()) {
            throw new BusinessException(2402, "凭证不属于当前任务企业及期间", HttpStatus.FORBIDDEN);
        }
        validateRequestPeriod(request);
        validateVoucherDate(request);
        validateEntryCount(request.entries());
        TrustedBusinessYearContext year = tenantTableRouteService.resolveAccountingBusinessYear(
            task, AccountingBusinessAction.VOUCHER_CREATE, request.year());
        try (AccountingBusinessReadScope readScope = tenantTableRouteService.currentAccountingBusinessRead(
                 task, AccountingBusinessAction.VOUCHER_CREATE, year);
             VoucherBusinessScope scope = tenantTableRouteService.currentScheduledVoucherBusiness(task)) {
            VoucherRecord record = prepareFixedVoucher(request, "system", year, readScope);
            task.requireAuditSession(voucherSessions);
            if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                    .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())) {
                throw new IllegalStateException("系统任务凭证缺少原可写事务");
            }
            var auditPrepared = new java.util.concurrent.atomic.AtomicBoolean();
            TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override public void beforeCommit(boolean readOnly) {
                        if (readOnly || !auditPrepared.get()) {
                            throw new IllegalStateException("系统任务凭证审计尚未准备，禁止提交");
                        }
                    }
                });
            VoucherRecord saved = persistCreatedVoucher(request, record, scope, null, null);
            try (AccountingBusinessWriteScope references = tenantTableRouteService.currentVoucherReferenceWrite(
                task, AccountingBusinessAction.VOUCHER_CREATE, year)) {
                markVoucherReferences(readScope, references, saved.entries());
            }
            VoucherRecord actual = requirePersistedVoucher(scope, saved);
            VoucherCoreRow.Voucher persisted = voucherCoreMapper.findVoucherRow(scope, actual.voucherId())
                .orElseThrow(() -> new IllegalStateException("系统任务凭证写后主体不可核"));
            if (persisted.creatorUserId != null) throw new IllegalStateException("系统任务凭证制单主体不应为用户");
            systemTaskAuditWriter.appendVoucherDraft(task, new ScheduledVoucherAuditIntent(task, scope, actual));
            auditPrepared.set(true);
            return saved.toResponse();
        }
    }

    private VoucherRecord prepareFixedVoucher(VoucherCreateRequest request, String createdBy,
        TrustedBusinessYearContext year, AccountingBusinessReadScope readScope) {
        String versionCode = resolveVersionCode(request, year);
        List<VoucherEntryRecord> entries = buildEntries(request, versionCode, 0, false, false, readScope);
        validateBalance(entries);
        return validatedDraft(request, createdBy, versionCode, entries);
    }

    private VoucherRecord validatedDraft(VoucherCreateRequest request, String createdBy, String versionCode,
        List<VoucherEntryRecord> entries) {
        return new VoucherRecord(0, request.tenantCode(), request.year(), request.month(), versionCode,
            request.voucherType().trim(), "", "", request.voucherDate(), request.normalizedSummary(),
            request.source() == null || request.source().isBlank() ? "手工录入" : request.source().trim(),
            request.sourceNo() == null ? "" : request.sourceNo().trim(), request.sourceVersion(), "草稿",
            createdBy, "", "", LocalDateTime.now(), null, null, entries);
    }

    private VoucherRecord persistCreatedVoucher(VoucherCreateRequest request, VoucherRecord record,
        VoucherBusinessScope scope, Long creatorUserId, VoucherController.ManualDraftCreation manualCreation) {
        if (manualCreation == null) {
            periodService.ensureAccountingMutationAllowed(scope, request.year(), request.month(), "新增凭证");
        } else {
            requireManualVoucherDate(scope, request.voucherDate());
            periodService.ensureOpenVoucherPeriod(scope, request.year(), request.month(), "新增手工凭证");
        }
        VoucherRecord numbered = bindVoucherType(scope, record, request.voucherTypeId()).withInternalNo(internalNo(scope,
            request.tenantCode(), request.year(), request.month()));
        if (creatorUserId != null) requireEditableFields(scope, creatorUserId, Map.of(
            VoucherAuditFieldCatalog.ENTRY, VoucherAuditFieldCatalog.configurableSensitiveFields(VoucherAuditFieldCatalog.ENTRY)));
        VoucherRecord saved = persistVoucher(scope, numbered, true, true, creatorUserId, false, manualCreation, null);
        recordSummaries(scope, request.tenantCode(), request.summary(), request.entries(), true);
        return saved;
    }

    private AccountingBusinessAction accountingAction(VoucherBusinessAction voucherAction) {
        return switch (voucherAction) {
            case VOUCHER_CREATE -> AccountingBusinessAction.VOUCHER_CREATE;
            case VOUCHER_EDIT -> AccountingBusinessAction.VOUCHER_EDIT;
            case VOUCHER_IMPORT -> AccountingBusinessAction.VOUCHER_IMPORT;
            default -> throw new IllegalArgumentException("凭证年度校验动作无效");
        };
    }

    private VoucherYearBinding resolveVoucherYear(String tenantCode, int year, AccountingBusinessAction action) {
        BusinessWriteRoute route = tenantTableRouteService.currentExclusiveWrite();
        if (!Objects.equals(tenantCode, route.getTenantCode())) {
            throw new BusinessException(2402, "凭证不属于当前企业", HttpStatus.FORBIDDEN);
        }
        TrustedBusinessYearContext yearContext = tenantTableRouteService.resolveAccountingBusinessYear(
            route, action, year);
        return new VoucherYearBinding(route, action, yearContext);
    }

    private void markVoucherReferences(VoucherYearBinding binding, AccountingBusinessReadScope readScope,
        List<VoucherEntryRecord> entries) {
        if (entries.isEmpty()) return;
        try (AccountingBusinessWriteScope writeScope = tenantTableRouteService.currentVoucherReferenceWrite(
            binding.route(), binding.action(), binding.year())) {
            markVoucherReferences(readScope, writeScope, entries);
        }
    }

    private void markVoucherReferences(AccountingBusinessReadScope readScope, AccountingBusinessWriteScope writeScope,
        List<VoucherEntryRecord> entries) {
        Set<String> subjects = new java.util.LinkedHashSet<>();
        Set<VoucherAuxiliaryReference> auxiliaryValues = new java.util.LinkedHashSet<>();
        for (VoucherEntryRecord entry : entries) {
            subjects.add(entry.subjectCode());
            if (entry.auxiliaries() != null) for (VoucherEntryAuxiliaryRecord auxiliary : entry.auxiliaries()) {
                auxiliaryValues.add(new VoucherAuxiliaryReference(auxiliary.dimCode(), auxiliary.valueCode(), null));
            }
            if (entry.combinations() != null) for (var combination : entry.combinations()) {
                for (var item : combination.items()) {
                    auxiliaryValues.add(new VoucherAuxiliaryReference(item.dimCode(), item.valueCode(), Long.valueOf(item.valueId())));
                }
            }
        }
        if (subjects.isEmpty() && auxiliaryValues.isEmpty()) return;
        for (String subjectCode : subjects) {
            subjectService.markBusinessSubjectUsed(readScope, writeScope, subjectCode, "凭证管理");
        }
        for (VoucherAuxiliaryReference value : auxiliaryValues) {
            int changed = auxiliaryService.markBusinessValueUsed(writeScope, value.dimCode(), value.valueCode(), value.valueId(), "凭证管理");
            if (value.valueId() != null && changed != 1
                && (changed != 0 || auxiliaryService.findBusinessValueById(readScope, value.dimCode(), value.valueId())
                    .filter(item -> item.enabled() && value.valueCode().equals(item.valueCode())).isEmpty())) {
                throw new TenantLifecycleFenceException("凭证组合的辅助值引用已变化");
            }
        }
    }

    private record VoucherYearBinding(BusinessWriteRoute route, AccountingBusinessAction action,
        TrustedBusinessYearContext year) { }

    private record VoucherAuxiliaryReference(String dimCode, String valueCode, Long valueId) { }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherResponse update(long voucherId, VoucherCreateRequest request) {
        requireManualDraftEntries(request);
        return updateDraft(voucherId, request, true);
    }

    private static Integer requestedAttachmentCount(VoucherCreateRequest request) {
        JsonNode value = request.attachmentCount();
        if (value == null || value.isNull()) return null;
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 0 || value.intValue() > 999) {
            throw new BusinessException(4001, "附单据数须为0至999的整数", HttpStatus.BAD_REQUEST);
        }
        return value.intValue();
    }

    private static int defaultAttachmentCount(VoucherCreateRequest request) {
        Integer requested = requestedAttachmentCount(request);
        return requested == null ? 0 : requested;
    }

    private void requireManualDraftEntries(VoucherCreateRequest request) {
        validateEntryCount(request.entries());
        for (int index = 0; index < request.entries().size(); index++) {
            VoucherEntryRequest entry = request.entries().get(index);
            if (entry == null) {
                throw new BusinessException(2404, "凭证分录不能为空", HttpStatus.BAD_REQUEST);
            }
            if (entry.sourceLineNo() != null || entry.sourceAggregationKey() != null
                || entry.sourceRuleEntrySequence() != null || !entry.sourceLineNos().isEmpty()) {
                throw new BusinessException(2404, "第 " + (index + 1) + " 条分录不能由手工请求登记外部来源",
                    HttpStatus.BAD_REQUEST);
            }
            if (entry.summary() == null || entry.summary().isBlank()) {
                throw new BusinessException(2404, "请填写第 " + (index + 1) + " 条分录的摘要", HttpStatus.BAD_REQUEST);
            }
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherResponse updateFromBusiness(long voucherId, VoucherCreateRequest request) {
        return updateDraft(voucherId, request, false);
    }

    /** 供已完成外部 API 鉴权的同步更新调用；只允许草稿或已复核未记账凭证。 */
    @Transactional
    public VoucherResponse updateFromExternal(long voucherId, VoucherCreateRequest request, String tenantCode) {
        if (!tenantCode.equals(request.tenantCode())) {
            throw new BusinessException(2410, "不能修改为其他企业的凭证", HttpStatus.FORBIDDEN);
        }
        VoucherRecord current = voucherForExternalWrite(voucherId, tenantCode);
        if (!"草稿".equals(current.status()) && !"待复核".equals(current.status()) && !"已审核".equals(current.status())) {
            throw new BusinessException(2411, "只有草稿、待复核或已复核未记账凭证允许外部更新", HttpStatus.BAD_REQUEST);
        }
        periodService.ensureAccountingMutationAllowed(current.tenantCode(), current.year(), current.month(), "外部更新凭证");
        validateRequestPeriod(request);
        periodService.ensureAccountingMutationAllowed(request.tenantCode(), request.year(), request.month(), "外部更新凭证");
        validateVoucherDate(request);
        validateEntryCount(request.entries());
        String validationVersionCode = resolveDraftValidationVersion(request);
        List<VoucherEntryRecord> entries = buildEntries(request, validationVersionCode, voucherId, true, true);
        validateBalance(entries);
        boolean periodChanged = current.year() != request.year() || current.month() != request.month();
        String nextInternalNo = periodChanged ? internalNo(request.tenantCode(), request.year(), request.month()) : current.internalNo();
        VoucherRecord rewritten = current.withDraftContent(request, current.versionCode(), nextInternalNo, entries);
        VoucherRecord saved = voucherRepository.save("待复核".equals(current.status())
            ? rewritten.submittedForReview()
            : rewritten.returnedToDraft());
        entries.forEach(entry -> subjectRepository.markUsed(request.tenantCode(), request.year(), validationVersionCode, entry.subjectCode(), "凭证管理"));
        auditService.record(request.tenantCode(), "外部更新凭证", "凭证", String.valueOf(saved.voucherId()), current.summary(), saved.summary());
        if ("待复核".equals(current.status())) {
            notifyVoucherReviewers(saved);
        }
        return saved.toResponse();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherResponse updateFromExternal(VoucherWriteTarget target, VoucherCreateRequest request) {
        requireExternalWriteDependencies(target);
        long voucherId = requireExpectedVoucherId(target);
        ExternalVoucherWriteScope scope = tenantTableRouteService.currentExternalDocumentVoucherWrite(target);
        boolean auditDeferred = false;
        try {
            VoucherRecord current = externalVoucherForWrite(scope, voucherId);
            Long creatorBefore = externalVoucherCreator(scope, voucherId);
            requireRequestedTenant(request.tenantCode(), scope.getTenantCode());
            if (!"草稿".equals(current.status()) && !"待复核".equals(current.status())
                && !"已审核".equals(current.status())) {
                throw new BusinessException(2411, "只有草稿、待复核或已复核未记账凭证允许外部更新",
                    HttpStatus.BAD_REQUEST);
            }
            requireExplicitCombinationEdit(current, request);
            periodService.ensureAccountingMutationAllowed(scope, current.year(), current.month(),
                "外部更新凭证");
            validateRequestPeriod(request);
            periodService.ensureAccountingMutationAllowed(scope, request.year(), request.month(),
                "外部更新凭证");
            validateVoucherDate(request);
            validateEntryCount(request.entries());
            requireOriginalDraftVersion(current, request);
            List<VoucherEntryRecord> entries;
            try (AccountingBusinessReadScope readScope = tenantTableRouteService.currentVoucherValidationRead(
                scope, request.year())) {
                String versionCode = resolveDraftValidationVersion(readScope);
                entries = buildEntries(request, versionCode, voucherId, false, false, readScope);
                validateBalance(entries);
            }
            boolean periodChanged = current.year() != request.year() || current.month() != request.month();
            String nextInternalNo = periodChanged
                ? internalNo(scope, request.tenantCode(), request.year(), request.month()) : current.internalNo();
            VoucherRecord rewritten = current.withDraftContent(request, current.versionCode(), nextInternalNo, entries);
            rewritten = typeForDraftChange(scope, current, rewritten, request.voucherTypeId());
            VoucherRecord next = "待复核".equals(current.status())
                ? rewritten.submittedForReview() : rewritten.returnedToDraft();
            var pending = externalVoucherAuditWriter.begin(scope, target);
            VoucherRecord saved = persistVoucher(scope, next, false, true);
            VoucherRecord actual = requirePersistedVoucher(scope, saved);
            if ("待复核".equals(current.status())) publishPendingReview(scope, target, actual);
            externalVoucherAuditWriter.append(pending, new ExternalVoucherAuditIntent(scope, target,
                TenantExternalVoucherAuditWriter.Operation.UPDATE, current, creatorBefore, actual,
                externalVoucherCreator(scope, actual.voucherId())));
            auditDeferred = true;
            return saved.toResponse();
        } finally {
            if (!auditDeferred) scope.close();
        }
    }

    private VoucherResponse updateDraft(long voucherId, VoucherCreateRequest request, boolean manualChange) {
        ensureCurrentTenant(request.tenantCode());
        if (request.entryTemplateRef() != null && (!manualChange || tenantTableRouteService == null)) {
            throw entryTemplateApplicationConflict();
        }
        VoucherWriteContext writeContext = voucherForWrite(voucherId, VoucherBusinessAction.VOUCHER_EDIT);
        VoucherRecord current = writeContext.voucher();
        if (!current.tenantCode().equals(request.tenantCode())) {
            throw new BusinessException(2410, "不能修改为其他企业的凭证", HttpStatus.FORBIDDEN);
        }
        if (tenantTableRouteService != null) {
            return updateFixedDraft(voucherId, request, manualChange, current, writeContext);
        }
        periodService.ensureAccountingMutationAllowed(current.tenantCode(), current.year(), current.month(), "修改凭证");
        if (!"草稿".equals(current.status())) {
            throw new BusinessException(2411, "只有草稿凭证允许编辑", HttpStatus.BAD_REQUEST);
        }
        validateRequestPeriod(request);
        validateDraftEditDate(current, request, manualChange);
        periodService.ensureAccountingMutationAllowed(request.tenantCode(), request.year(), request.month(), "修改凭证");
        validateEntryCount(request.entries());
        requireOriginalDraftVersion(current, request);
        String validationVersionCode = resolveDraftValidationVersion(request);
        if (manualChange) {
            requireManualVoucherLineLimit(request);
            requireManualDraftAmountPrecision(current.entries(), request.entries());
        }
        List<VoucherEntryRecord> entries = buildEntries(request, validationVersionCode, voucherId,
            true, true, null, manualChange);
        validateBalance(entries);
        boolean periodChanged = current.year() != request.year() || current.month() != request.month();
        String nextInternalNo = periodChanged
            ? internalNo(request.tenantCode(), request.year(), request.month())
            : current.internalNo();
        VoucherRecord rewritten = current.withDraftContent(request, current.versionCode(), nextInternalNo, entries, manualChange);
        Integer count = manualChange ? requestedAttachmentCount(request) : null;
        if (count != null) rewritten = rewritten.withAttachmentCount(count);
        VoucherRecord saved = voucherRepository.save(rewritten);
        entries.forEach(entry -> subjectRepository.markUsed(request.tenantCode(), request.year(), validationVersionCode, entry.subjectCode(), "凭证管理"));
        recordSummaries(request.tenantCode(), request.summary(), request.entries());
        auditService.record(request.tenantCode(), "修改凭证", "凭证", String.valueOf(saved.voucherId()), current.summary(), saved.summary());
        if (manualChange) {
            externalDocumentManualChangeService.markVoucherChanged(voucherId, request.tenantCode());
        }
        return saved.toResponse();
    }

    private VoucherResponse updateFixedDraft(long voucherId, VoucherCreateRequest request, boolean manualChange,
        VoucherRecord current, VoucherWriteContext writeContext) {
        Long expectedRevision = manualChange ? expectedDraftRevision(request) : null;
        long observedRevision = requireDraftRevision(writeContext.draftRevision());
        if (expectedRevision != null && observedRevision != expectedRevision) throw draftRevisionConflict();
        if (!"草稿".equals(current.status())) {
            throw new BusinessException(2411, "只有草稿凭证允许编辑", HttpStatus.BAD_REQUEST);
        }
        if (hasPostingEvidence(current)) {
            throw new BusinessException(2413, "存在记账事实的凭证须按来源办理更正", HttpStatus.CONFLICT);
        }
        requirePostingHistoryKnown(current);
        validateRequestPeriod(request);
        validateDraftEditDate(current, request, manualChange);
        requireExplicitCombinationEdit(current, request);
        validateEntryCount(request.entries());
        requireOriginalDraftVersion(current, request);
        if (manualChange) {
            withVoucherWriteScope(writeContext, VoucherBusinessAction.VOUCHER_EDIT, scope -> {
                var amounts = VoucherAuditFieldCatalog.configurableSensitiveFields(VoucherAuditFieldCatalog.ENTRY);
                // 先核能否读取，然后才允许将完整请求中的金额同原值比较。
                requireEditableFields(scope, scope.targetCreatorUserId(), Map.of(VoucherAuditFieldCatalog.ENTRY, amounts), amounts);
                return null;
            });
            requireManualDraftAmountPrecision(current.entries(), request.entries());
        }
        AccountingBusinessAction accountingAction = AccountingBusinessAction.VOUCHER_EDIT;
        VoucherYearBinding binding = resolveVoucherYear(request.tenantCode(), request.year(), accountingAction);
        try (AccountingBusinessReadScope readScope = tenantTableRouteService.currentAccountingBusinessRead(
            binding.route(), accountingAction, binding.year())) {
            String validationVersionCode = resolveDraftValidationVersion(request, binding.year());
            var template = requireApplicableEntryTemplate(request, validationVersionCode, readScope);
            List<VoucherEntryRecord> entries = buildEntries(request, validationVersionCode, voucherId,
                false, false, readScope, manualChange);
            validateBalance(entries);
            boolean periodChanged = current.year() != request.year() || current.month() != request.month();
            VoucherRecord content = current.withDraftContent(request, current.versionCode(), current.internalNo(), entries, manualChange);
            Integer count = manualChange ? requestedAttachmentCount(request) : null;
            VoucherRecord rewritten = count == null ? content : content.withAttachmentCount(count);
            return withVoucherWriteScope(writeContext, VoucherBusinessAction.VOUCHER_EDIT, scope -> {
                if (manualChange) {
                    requireManualVoucherLineLimit(request);
                    requireManualVoucherDate(scope, request.voucherDate());
                }
                ensureOriginalVoucherPeriodWritable(scope, writeContext, "修改凭证", manualChange);
                if (periodChanged) {
                    if (manualChange) {
                        periodService.ensureOpenVoucherPeriod(scope, request.year(), request.month(), "修改凭证");
                    } else {
                        periodService.ensureAccountingMutationAllowed(scope, request.year(), request.month(), "修改凭证");
                    }
                }
                VoucherRecord numbered = periodChanged
                    ? rewritten.withInternalNo(internalNo(scope, request.tenantCode(), request.year(), request.month()))
                    : rewritten;
                VoucherRecord candidate = typeForDraftChange(scope, current, numbered, request.voucherTypeId());
                boolean applied = template != null && entryTemplateSnapshots.recordApplication(scope, voucherId, template);
                boolean originalEntries = manualChange && !periodChanged
                    && sameVoucherEntries(current.entries(), candidate.entries(), false);
                VoucherRecord target = originalEntries
                    ? candidate.withPersistedIdentifiers(voucherId, current.entries()) : candidate;
                boolean originalContent = originalEntries
                    && sameVoucher(current.withAttachmentCount(target.attachmentCount()), target);
                if (originalContent && Objects.equals(current.attachmentCount(), candidate.attachmentCount()) && !applied) {
                    return current.toResponse().withDraftRevision(observedRevision);
                }
                if (observedRevision == Long.MAX_VALUE) throw draftRevisionConflict();
                var pending = beginVoucherAudit(scope);
                if (!originalEntries) {
                    requireEditableFields(scope, scope.targetCreatorUserId(), Map.of(
                        VoucherAuditFieldCatalog.ENTRY, VoucherAuditFieldCatalog.configurableSensitiveFields(VoucherAuditFieldCatalog.ENTRY)),
                        unchangedDraftAmounts(current.entries(), numbered.entries()));
                }
                VoucherRecord persisted = persistVoucher(scope, target, false, !originalEntries, null, false, null, expectedRevision);
                if (manualChange) businessVoucherLinkService.markVoucherChanged(scope, voucherId);
                if (!originalContent) {
                    recordSummaries(scope, request.tenantCode(), request.summary(), request.entries(), false);
                }
                if (!originalEntries) markVoucherReferences(binding, readScope, persisted.entries());
                if (manualChange) externalDocumentManualChangeService.markVoucherChanged(voucherId, request.tenantCode());
                var written = voucherCoreMapper.findVoucherRow(scope, voucherId).orElseThrow(VoucherService::draftRevisionConflict);
                long savedRevision = requireDraftRevision(written);
                if (savedRevision != observedRevision + 1) throw draftRevisionConflict();
                if (!Objects.equals(persisted.attachmentCount(), written.requireAttachmentCount())) {
                    throw new IllegalStateException("凭证附单据数写后读回不符");
                }
                prepareVoucherAudit(pending, scope, VoucherAuditOperation.UPDATE, current, persisted);
                return persisted.toResponse().withDraftRevision(savedRevision);
            });
        }
    }

    private static long expectedDraftRevision(VoucherCreateRequest request) {
        JsonNode value = request.expectedDraftRevision();
        String text = value == null ? null : value.textValue();
        if (text != null && text.matches("[1-9][0-9]{0,18}")) {
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException invalid) {
                throw new BusinessException(4002, "草稿前序须为有效的正十进制字符串", HttpStatus.BAD_REQUEST);
            }
        }
        throw new BusinessException(4002, "草稿前序须为有效的正十进制字符串", HttpStatus.BAD_REQUEST);
    }

    private static long requireDraftRevision(VoucherCoreRow.Voucher row) {
        return requireDraftRevision(row.draftRevision);
    }

    private static long requireDraftRevision(Long revision) {
        if (revision == null || revision <= 0) throw draftRevisionConflict();
        return revision;
    }

    private static BusinessException draftRevisionConflict() {
        return new BusinessException(2407, "凭证草稿已变化或修订不可用，请重新读取", HttpStatus.CONFLICT);
    }

    public record AuxiliarySupplementResult(String voucherId, String expectedState, boolean changed, List<String> entryIds) { }

    private record AuxiliarySupplementPlan(VoucherWriteContext context, VoucherYearBinding year,
        VoucherRecord proposed, List<VoucherEntryRecord> updates, List<String> entryIds) { }

    /** 只向当前有权编辑辅助核算的本企草稿签发原始前序。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public String draftAuxiliarySupplementState(long voucherId) {
        return withDraftSupplementScope(voucherId, (context, scope) ->
            auxiliarySupplementState(context.voucher(), scope.targetCreatorUserId()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuxiliarySupplementEditorState draftAuxiliarySupplementEditor(long ruleId, long voucherId, long entryId) {
        return withDraftSupplementScope(voucherId, (context, write) -> {
            var voucher = context.voucher();
            var original = voucher.entries().stream().filter(entry -> entry.entryId() == entryId).findFirst()
                .orElseThrow(() -> new BusinessException(2418, "原分录不属于当前凭证", HttpStatus.BAD_REQUEST));
            var projection = detailVisible(voucherId);
            JsonNode visible = null;
            for (var line : projection.path("entries")) {
                if (Long.toString(entryId).equals(line.path("entryId").textValue())) { visible = line; break; }
            }
            if (visible == null || !original.subjectCode().equals(visible.path("subjectCode").textValue())
                || !visible.path("debitAmountText").isTextual() || !visible.path("creditAmountText").isTextual()
                || !visible.has("auxiliaries") || visible.path("auxiliaries").isTextual()
                || original.combinations() != null && !original.combinations().isEmpty() && !visible.path("combinations").isArray()) {
                throw new BusinessException(3001, "当前权限无法读取补录所需的原分录字段", HttpStatus.FORBIDDEN);
            }
            if (original.auxiliaries() != null && !original.auxiliaries().isEmpty()) {
                throw new BusinessException(2418, "原分录平面辅助明细缺少完整分配，无法从清单直接重建", HttpStatus.CONFLICT);
            }
            String debit = visible.path("debitAmountText").textValue();
            String credit = visible.path("creditAmountText").textValue();
            var groups = original.combinations() == null || original.combinations().isEmpty()
                ? List.of(new AuxiliarySupplementEditorState.Group(debit, credit, List.of()))
                : original.combinations().stream().map(group -> new AuxiliarySupplementEditorState.Group(
                    group.debit().toPlainString(), group.credit().toPlainString(), group.items().stream()
                        .map(item -> new AuxiliarySupplementEditorState.Item(item.dimTypeId(), item.valueId(), item.valueName())).toList())).toList();
            var action = AccountingBusinessAction.VOUCHER_EDIT;
            var year = tenantTableRouteService.resolveAccountingBusinessYear(context.route(), action, voucher.year());
            try (var read = tenantTableRouteService.currentAccountingBusinessRead(context.route(), action, year)) {
                if (!voucher.versionCode().equals(read.getVersionCode())) {
                    throw new BusinessException(2425, "原凭证科目版本已变化，不能直接补录", HttpStatus.CONFLICT);
                }
                var requirements = voucherSupplementRequirements(read, ruleId, original.subjectCode());
                Map<String, Boolean> required = new LinkedHashMap<>();
                requirements.forEach((key, requirement) -> required.put(key, requirement.required()));
                return new AuxiliarySupplementEditorState(auxiliarySupplementState(voucher, write.targetCreatorUserId()),
                    debit, credit, null, groups, auxiliaryService.supplementEditorOptions(read, required));
            }
        });
    }

    private <T> T withDraftSupplementScope(long voucherId,
        java.util.function.BiFunction<VoucherWriteContext, VoucherBusinessScope, T> work) {
        if (tenantTableRouteService == null) throw new TenantLifecycleFenceException("凭证补录固定写入未接线");
        var context = voucherForWrite(voucherId, VoucherBusinessAction.VOUCHER_EDIT);
        requireSupplementableDraft(context.voucher());
        return withVoucherWriteScope(context, VoucherBusinessAction.VOUCHER_EDIT, scope -> {
            requireAuxiliarySupplementFields(scope);
            var voucher = context.voucher();
            ensureVoucherMutationAllowed(scope, voucher.tenantCode(), voucher.year(), voucher.month(), "补录凭证辅助维度");
            return work.apply(context, scope);
        });
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AuxiliarySupplementResult> supplementDraftAuxiliaries(long ruleId, VoucherAuxiliarySupplementRequest request) {
        if (request == null) throw new IllegalArgumentException("凭证辅助维度补录请求不能为空");
        if (tenantTableRouteService == null) throw new TenantLifecycleFenceException("凭证补录固定写入未接线");
        ensureCurrentTenant(request.tenantCode());
        var route = tenantTableRouteService.currentExclusiveWrite();
        if (!route.getTenantCode().equals(request.tenantCode())) {
            throw new BusinessException(2402, "凭证不属于当前企业", HttpStatus.FORBIDDEN);
        }
        var grouped = new LinkedHashMap<Long, List<VoucherAuxiliarySupplementRequest.Target>>();
        for (var target : request.targets()) grouped.computeIfAbsent(target.voucherId(), ignored -> new ArrayList<>()).add(target);
        var plans = new LinkedHashMap<Long, AuxiliarySupplementPlan>();
        for (long id : grouped.keySet().stream().sorted().toList()) {
            var context = voucherForWrite(route, id, VoucherBusinessAction.VOUCHER_EDIT);
            plans.put(id, planAuxiliarySupplement(context, ruleId, grouped.get(id)));
        }
        var results = new ArrayList<AuxiliarySupplementResult>();
        for (long id : grouped.keySet()) {
            results.add(persistAuxiliarySupplement(plans.get(id), request.reason()));
        }
        return List.copyOf(results);
    }

    private AuxiliarySupplementPlan planAuxiliarySupplement(VoucherWriteContext context, long ruleId,
        List<VoucherAuxiliarySupplementRequest.Target> targets) {
        var current = context.voucher();
        requireSupplementableDraft(current);
        var action = AccountingBusinessAction.VOUCHER_EDIT;
        var year = new VoucherYearBinding(context.route(), action,
            tenantTableRouteService.resolveAccountingBusinessYear(context.route(), action, current.year()));
        return withVoucherWriteScope(context, VoucherBusinessAction.VOUCHER_EDIT, scope -> {
            requireAuxiliarySupplementFields(scope);
            ensureVoucherMutationAllowed(scope, current.tenantCode(), current.year(), current.month(), "补录凭证辅助维度");
            var state = auxiliarySupplementState(current, scope.targetCreatorUserId());
            var replacements = new LinkedHashMap<Long, VoucherEntryRecord>();
            try (var read = tenantTableRouteService.currentAccountingBusinessRead(year.route(), year.action(), year.year())) {
                if (!current.versionCode().equals(read.getVersionCode())) {
                    throw new BusinessException(2425, "原凭证科目版本已变化，不能直接补录", HttpStatus.CONFLICT);
                }
                var entries = new LinkedHashMap<Long, VoucherEntryRecord>();
                for (var entry : current.entries()) {
                    if (entry.entryId() <= 0 || entry.voucherId() != current.voucherId()
                        || entries.putIfAbsent(entry.entryId(), entry) != null) {
                        throw new TenantLifecycleFenceException("凭证原分录身份无法核实");
                    }
                }
                for (var target : targets) {
                    if (!state.equals(target.expectedState())) {
                        throw new BusinessException(52033, "凭证已变化，请刷新后重新确认补录范围", HttpStatus.CONFLICT);
                    }
                    var original = entries.get(target.entryId());
                    if (original == null) throw new BusinessException(2418, "补录分录不属于当前凭证", HttpStatus.BAD_REQUEST);
                    var updated = supplementalEntry(read, ruleId, original, target.combinations());
                    if (original.auxiliaries() != null || !Objects.equals(original.combinations(), updated.combinations())) {
                        replacements.put(original.entryId(), updated);
                    }
                }
            }
            var entries = current.entries().stream().map(entry -> replacements.getOrDefault(entry.entryId(), entry)).toList();
            var proposed = current.withPersistedIdentifiers(current.voucherId(), entries);
            return new AuxiliarySupplementPlan(context, year, proposed, List.copyOf(replacements.values()),
                targets.stream().map(target -> Long.toString(target.entryId())).toList());
        });
    }

    private VoucherEntryRecord supplementalEntry(AccountingBusinessReadScope scope, long ruleId, VoucherEntryRecord original,
        List<VoucherEntryRequest.Combination> selections) {
        var input = new VoucherEntryRequest(original.subjectCode(), original.summary(), original.debitAmount(),
            original.creditAmount(), null, original.cashFlowItemKey(), original.sourceLineNo(), original.sourceAggregationKey(),
            original.sourceRuleEntrySequence(), original.sourceLineNos(), selections);
        var groups = voucherAuxiliaries.resolveEntryCombinations(input, scope, original.debitAmount(), original.creditAmount(),
            () -> voucherSupplementRequirements(scope, ruleId, original.subjectCode()));
        return new VoucherEntryRecord(original.entryId(), original.voucherId(), original.lineNo(), original.subjectCode(),
            original.subjectName(), original.summary(), original.debitAmount(), original.creditAmount(), null,
            original.cashFlowItemKey(), original.sourceLineNo(), original.sourceAggregationKey(),
            original.sourceRuleEntrySequence(), original.sourceLineNos(), groups);
    }

    private Map<String, AuxiliaryService.VoucherDimensionRequirement> voucherSupplementRequirements(
        AccountingBusinessReadScope scope, long ruleId, String subjectCode) {
        var subject = subjectService.findBusinessSubject(scope, subjectCode);
        if (subject == null || !subject.enabled() || !subject.leaf()) {
            throw new BusinessException(2418, "原凭证科目当前不可用于补录", HttpStatus.CONFLICT);
        }
        var current = voucherAuxiliaries.businessVoucherRequirements(scope, subject);
        var proposed = auxiliaryService.supplementRequirements(scope, ruleId, "凭证", subject,
            subjectService.findBusinessSubjects(scope));
        Map<String, AuxiliaryService.VoucherDimensionRequirement> requirements = new LinkedHashMap<>(current);
        for (var dimension : proposed.values()) {
            requirements.compute(dimension.dimTypeId(), (code, existing) -> existing == null
                ? voucherAuxiliaries.voucherDimensionRequirement(scope, code, dimension.required(), dimension.multiValue())
                : new AuxiliaryService.VoucherDimensionRequirement(existing.dimension(),
                    existing.required() || dimension.required(), existing.allowMultiple() && dimension.multiValue()));
        }
        return requirements;
    }

    private AuxiliarySupplementResult persistAuxiliarySupplement(AuxiliarySupplementPlan plan, String reason) {
        return withVoucherWriteScope(plan.context(), VoucherBusinessAction.VOUCHER_EDIT, scope -> {
            requireAuxiliarySupplementFields(scope);
            var before = plan.context().voucher();
            boolean changed = !plan.updates().isEmpty();
            var actual = before;
            if (changed) {
                var pending = beginVoucherAudit(scope);
                for (var entry : plan.updates()) {
                    voucherCoreMapper.prepareDraftEntryAuxiliaryReplacement(scope, before.voucherId(), entry.entryId());
                    writeEntryCombinations(scope, entry.entryId(), entry.combinations(), false);
                }
                voucherCoreMapper.advanceAuxiliaryDraftRevision(scope, before.voucherId());
                actual = requirePersistedVoucher(scope, plan.proposed());
                var year = plan.year();
                try (var read = tenantTableRouteService.currentAccountingBusinessRead(year.route(), year.action(), year.year())) {
                    markVoucherReferences(year, read, plan.updates());
                }
                businessVoucherLinkService.markVoucherChanged(scope, actual.voucherId());
                externalDocumentManualChangeService.markVoucherChanged(actual.voucherId(), actual.tenantCode());
                prepareVoucherAudit(pending, scope, VoucherAuditOperation.UPDATE, before, actual, reason);
            }
            return new AuxiliarySupplementResult(Long.toString(actual.voucherId()),
                auxiliarySupplementState(actual, scope.targetCreatorUserId()), changed, plan.entryIds());
        });
    }

    private void requireAuxiliarySupplementFields(VoucherBusinessScope scope) {
        requireEditableFields(scope, scope.targetCreatorUserId(), Map.of(VoucherAuditFieldCatalog.ENTRY, Set.of("auxiliaries")));
    }

    private static void requireSupplementableDraft(VoucherRecord current) {
        requirePostingHistoryKnown(current);
        if (hasPostingEvidence(current)) {
            throw new BusinessException(2413, "已记账凭证须按来源办理更正，不能直接补录", HttpStatus.CONFLICT);
        }
        if (!"草稿".equals(current.status()) || current.entries() == null || current.entries().isEmpty()
            || current.versionCode() == null || current.versionCode().isBlank()) {
            throw new BusinessException(2411, "仅可补录科目版本明确的草稿凭证，待审或已审凭证请先正式退回", HttpStatus.CONFLICT);
        }
    }

    private static String auxiliarySupplementState(VoucherRecord voucher, Long creator) {
        var before = AUDIT_JSON.createArrayNode().add("voucher.auxiliary-supplement.v1").add(voucher.tenantCode())
            .add(voucherAuditSnapshot(voucher, creator, true));
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(before.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("JDK未提供SHA-256", unavailable);
        }
    }

    public VoucherResponse review(long voucherId) {
        return review(voucherId, null);
    }

    public VoucherResponse review(long voucherId, Integer expectedVersion) {
        return runHomeVoucherAudit(mode -> review(voucherId, expectedVersion, mode));
    }

    private VoucherResponse review(long voucherId, Integer expectedVersion, HomeVoucherAuditMode mode) {
        VoucherWriteContext writeContext = voucherForWrite(voucherId, VoucherBusinessAction.VOUCHER_REVIEW);
        VoucherRecord current = writeContext.voucher();
        return withVoucherWriteScope(writeContext, VoucherBusinessAction.VOUCHER_REVIEW, scope -> {
            ensureVoucherMutationAllowed(scope, current.tenantCode(), current.year(), current.month(), "复核凭证");
            if (!"待复核".equals(current.status())) {
                throw new BusinessException(2407, "只有待复核凭证允许复核", HttpStatus.BAD_REQUEST);
            }
            if (expectedVersion != null && expectedVersion != current.submissionVersion()) {
                throw new BusinessException(2407, "凭证提交版本已变化，请刷新后再复核", HttpStatus.CONFLICT);
            }
            requireDifferentReviewer(scope, current);
            if (scope != null) validateStoredVoucherForTransition(current, AccountingBusinessAction.VOUCHER_REVIEW);
            if (planHomeReview(scope, current, VoucherAuditOperation.REVIEW, current.submissionVersion(), mode)) {
                return current.toResponse();
            }
            var pending = beginVoucherAudit(scope, mode == null ? null : mode.archive);
            VoucherRecord saved = persistVoucher(scope, current.withStatus("已审核", currentOperator()), false, false);
            updateVoucherLinkStatus(scope, voucherId, "REVIEWED");
            if (scope == null) auditService.record(current.tenantCode(), "复核凭证", "凭证", String.valueOf(current.voucherId()), current.status(), saved.status());
            else prepareVoucherAudit(pending, scope, VoucherAuditOperation.REVIEW, current, saved);
            return saved.toResponse();
        });
    }

    public VoucherResponse submit(long voucherId) {
        return runHomeVoucherAudit(mode -> submit(voucherId, mode), true);
    }

    private VoucherResponse submit(long voucherId, HomeVoucherAuditMode mode) {
        VoucherWriteContext writeContext = voucherForWrite(voucherId, VoucherBusinessAction.VOUCHER_SUBMIT);
        VoucherRecord current = writeContext.voucher();
        return withVoucherWriteScope(writeContext, VoucherBusinessAction.VOUCHER_SUBMIT, scope -> {
            ensureVoucherMutationAllowed(scope, current.tenantCode(), current.year(), current.month(), "提交复核");
            if (!"草稿".equals(current.status())) {
                throw new BusinessException(2424, "只有草稿凭证允许提交复核", HttpStatus.BAD_REQUEST);
            }
            if (current.submissionVersion() < 0 || current.submissionVersion() == Integer.MAX_VALUE) {
                throw new BusinessException(2424, "凭证提交版本不可用", HttpStatus.CONFLICT);
            }
            if (scope != null) validateStoredVoucherForTransition(current, AccountingBusinessAction.VOUCHER_SUBMIT);
            if (planHomeReview(scope, current, VoucherAuditOperation.SUBMIT, current.submissionVersion() + 1, mode)) {
                return current.toResponse();
            }
            VoucherRecord saved = submitPending(scope, current, mode == null ? null : mode.archive);
            return saved.toResponse();
        });
    }

    private void requireDifferentReviewer(VoucherBusinessScope scope, VoucherRecord voucher) {
        if (allowSameAuditor(voucher.tenantCode())) return;
        boolean sameUser;
        if (scope == null) {
            sameUser = Objects.equals(voucher.createdBy(), currentOperator());
        } else {
            Long creatorUserId = scope.targetCreatorUserId();
            if (creatorUserId == null) {
                throw new BusinessException(2416, "制单人身份无法核实，暂不能复核", HttpStatus.CONFLICT);
            }
            sameUser = creatorUserId == permissionService.currentPrincipal().userId();
        }
        if (sameUser) throw new BusinessException(2416, "复核人与制单人不能为同一人", HttpStatus.BAD_REQUEST);
    }

    private void validateStoredVoucherForTransition(VoucherRecord voucher, AccountingBusinessAction action) {
        if (hasPostingEvidence(voucher)) throw new BusinessException(2408, "已有记账事实的凭证须按来源办理更正", HttpStatus.CONFLICT);
        requirePostingHistoryKnown(voucher);
        var entries = voucher.entries();
        if (entries == null || entries.size() < 2
            || entries.stream().anyMatch(entry -> entry.debitAmount() == null || entry.creditAmount() == null)) {
            throw new BusinessException(2409, "原凭证分录或借贷金额不完整", HttpStatus.CONFLICT);
        }
        validateBalance(entries);
        VoucherYearBinding binding = resolveVoucherYear(voucher.tenantCode(), voucher.year(), action);
        try (AccountingBusinessReadScope scope = tenantTableRouteService.currentAccountingBusinessRead(
            binding.route(), action, binding.year())) {
            if (!Objects.equals(voucher.versionCode(), scope.getVersionCode())) {
                throw new BusinessException(2425, "原凭证科目版本与当前年度不一致，须先核实承接关系", HttpStatus.CONFLICT);
            }
            for (var entry : entries) {
                var subject = subjectService.findBusinessSubject(scope, entry.subjectCode());
                if (!subject.enabled() || !subject.leaf()) {
                    throw new BusinessException(2406, "凭证分录须使用当前可用的末级科目：" + entry.subjectCode(), HttpStatus.BAD_REQUEST);
                }
                BigDecimal debit = entry.debitAmount(), credit = entry.creditAmount();
                if (debit.signum() == 0 && credit.signum() == 0) {
                    throw new BusinessException(2405, "分录借方或贷方金额必须填写一项", HttpStatus.BAD_REQUEST);
                }
                List<VoucherEntryAuxiliaryRequest> auxiliaries = entry.auxiliaries() == null ? List.of()
                    : entry.auxiliaries().stream().map(item -> new VoucherEntryAuxiliaryRequest(item.dimCode(), item.valueCode())).toList();
                voucherAuxiliaries.validateStored(scope, subject, debit, credit, auxiliaries, entry.combinations());
            }
        }
    }

    private VoucherRecord submitPending(VoucherBusinessScope scope, VoucherRecord current) {
        return submitPending(scope, current, null);
    }

    private VoucherRecord submitPending(VoucherBusinessScope scope, VoucherRecord current, HomeVoucherArchive archive) {
        var pending = beginVoucherAudit(scope, archive);
        VoucherRecord submitted = current.submittedForReview();
        VoucherRecord saved;
        if (scope == null) {
            saved = persistVoucher(null, submitted, false, false);
        } else {
            int affected = voucherCoreMapper.updateVoucherForSubmission(scope, submitted.voucherId(),
                submitted.status(), submitted.reviewedBy(),
                submitted.reviewedAt() == null ? null : submitted.reviewedAt().toString(),
                submitted.submissionVersion());
            if (affected != 1) throw new IllegalStateException("凭证固定表主档写入数量不符");
            saved = submitted;
        }
        updateVoucherLinkStatus(scope, saved.voucherId(), "PENDING_REVIEW");

        if (scope == null) notifyVoucherReviewers(saved);
        else publishPendingReview(scope, saved);
        if (scope == null) auditService.record(saved.tenantCode(), "提交复核", "凭证", String.valueOf(saved.voucherId()), current.status(), saved.status());
        else prepareVoucherAudit(pending, scope, VoucherAuditOperation.SUBMIT, current, saved);
        return saved;
    }

    private VoucherRecord submitPending(VoucherRecord current) {
        VoucherRecord saved = voucherRepository.save(current.submittedForReview());
        updateVoucherLinkStatus((VoucherBusinessScope) null, saved.voucherId(), "PENDING_REVIEW");
        auditService.record(saved.tenantCode(), "提交复核", "凭证", String.valueOf(saved.voucherId()), current.status(), saved.status());
        notifyVoucherReviewers(saved);
        return saved;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherResponse returnToDraft(long voucherId) {
        return moveToDraft(voucherId, null, null, "同步更新关联业务凭证", null);
    }

    public VoucherResponse rejectReview(long voucherId, Integer expectedVersion, String reason) {
        requireReviewReturnReason(reason);
        return runHomeVoucherAudit(mode -> moveToDraft(voucherId, VoucherAuditOperation.RETURN, expectedVersion, reason, mode), true);
    }

    public VoucherResponse cancelReview(long voucherId, Integer expectedVersion) {
        return runHomeVoucherAudit(mode -> moveToDraft(voucherId, VoucherAuditOperation.CANCEL_REVIEW, expectedVersion, null, mode));
    }

    private VoucherResponse moveToDraft(long voucherId, VoucherAuditOperation requested, Integer expectedVersion, String reason,
        HomeVoucherAuditMode mode) {
        if (requested != null && (expectedVersion == null || expectedVersion < 0)) {
            throw new BusinessException(2413, "请提供凭证的提交版本", HttpStatus.BAD_REQUEST);
        }
        VoucherWriteContext writeContext = voucherForWrite(voucherId, VoucherBusinessAction.VOUCHER_REVIEW);
        VoucherRecord current = writeContext.voucher();
        ensureCrossTenantReviewStatus(current, "退回");
        return withVoucherWriteScope(writeContext, VoucherBusinessAction.VOUCHER_REVIEW, scope -> {
            ensureVoucherMutationAllowed(scope, current.tenantCode(), current.year(), current.month(), "退回凭证");
            VoucherAuditOperation operation = switch (current.status()) {
                case "待复核" -> VoucherAuditOperation.RETURN;
                case "已审核" -> VoucherAuditOperation.CANCEL_REVIEW;
                case null, default -> null;
            };
            if (operation == null || requested != null && requested != operation || hasPostingEvidence(current)) {
                String message = requested == VoucherAuditOperation.RETURN ? "只有未记账的待复核凭证允许复核退回"
                    : requested == VoucherAuditOperation.CANCEL_REVIEW ? "只有未记账的已复核凭证允许取消复核"
                    : "只有未记账的待复核或已复核凭证允许退回";
                throw new BusinessException(2413, message, HttpStatus.BAD_REQUEST);
            }
            if (expectedVersion != null && expectedVersion != current.submissionVersion()) {
                throw new BusinessException(2413, "凭证提交版本已变化，请刷新后再操作", HttpStatus.CONFLICT);
            }
            if (scope != null) requirePostingHistoryKnown(current);
            String returnReason = operation == VoucherAuditOperation.RETURN ? reason : null;
            if (operation == VoucherAuditOperation.RETURN && requested != null) requireDifferentReviewer(scope, current);
            if (planHomeReview(scope, current, operation, current.submissionVersion(), mode)) return current.toResponse();
            var pending = beginVoucherAudit(scope, mode == null ? null : mode.archive);
            VoucherRecord saved = persistVoucher(scope, current.returnedToDraft(), false, false);
            updateVoucherLinkStatus(scope, voucherId, "DRAFT");

            // 草稿回退同时服务于来源同步和取消复核。只有明确的复核退回动作产生待修改通知。
            if (requested == VoucherAuditOperation.RETURN) {
                if (scope != null) {
                    publishHomeReviewReturn(scope, saved);
                } else {
                    String returnEventKey = "voucher:" + current.voucherId() + ":review-returned:" + current.submissionVersion();
                    notifyVoucherCreator(current, NoticeType.VOUCHER_REVIEW_RETURNED, returnEventKey,
                        "凭证复核退回", "凭证 " + current.internalNo() + " 已被退回至草稿，请修改后重新提交。");
                }
            }
            if (scope == null) {
                var details = AUDIT_JSON.createObjectNode();
                details.put("status", saved.status());
                details.put("submissionVersion", current.submissionVersion());
                if (returnReason != null) details.put("returnReason", returnReason);
                auditService.record(current.tenantCode(), operation.summary, "凭证", String.valueOf(current.voucherId()), current.status(), details);
            } else prepareVoucherAudit(pending, scope, operation, current, saved, returnReason);
            return saved.toResponse();
        });
    }

    private static void requireReviewReturnReason(String reason) {
        if (reason == null || reason.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(reason)) {
            throw new BusinessException(2413, "请填写有效的复核退回原因", HttpStatus.BAD_REQUEST);
        }
    }

    private VoucherResponse runHomeVoucherAudit(Function<HomeVoucherAuditMode, VoucherResponse> work) {
        return runHomeVoucherAudit(work, false);
    }

    private VoucherResponse runHomeVoucherAudit(Function<HomeVoucherAuditMode, VoucherResponse> work, boolean publishNotice) {
        if (TransactionSynchronizationManager.isActualTransactionActive() || voucherItemTransaction == null) {
            return work.apply(null);
        }
        if (tenantTableRouteService == null || voucherCoreMapper == null || voucherSessions == null) {
            return voucherItemTransaction.execute(status -> work.apply(null));
        }
        if (voucherArchivePrefetcher == null) throw new IllegalStateException("本企凭证归档读取未装配");
        var mode = new HomeVoucherAuditMode();
        var outcome = new java.util.concurrent.atomic.AtomicInteger(-1);
        voucherItemTransaction.executeWithoutResult(status -> {
            trackVoucherAuditCompletion(outcome);
            work.apply(mode);
            status.setRollbackOnly();
        });
        if (!mode.checked || outcome.get() != TransactionSynchronization.STATUS_ROLLED_BACK) {
            throw new IllegalStateException("本企凭证归档准备结果未确认");
        }
        mode.planning = false;
        for (int attempt = 0; attempt < 3; attempt++) {
            mode.archive = mode.source == null ? null : voucherArchivePrefetcher.prefetchHomeVoucher(mode.source);
            outcome.set(-1);
            try {
                org.springframework.transaction.support.TransactionCallback<VoucherResponse> write = status -> {
                    trackVoucherAuditCompletion(outcome);
                    return work.apply(mode);
                };
                VoucherResponse response = publishNotice
                    ? Objects.requireNonNull(voucherTransactions, "凭证通知主事务未装配").execute(voucherItemTransaction, write)
                    : voucherItemTransaction.execute(write);
                if (response == null || outcome.get() != TransactionSynchronization.STATUS_COMMITTED) {
                    throw new IllegalStateException("本企凭证提交结果未确认");
                }
                return response;
            } catch (ArchiveSnapshotChanged changed) {
                if (outcome.get() != TransactionSynchronization.STATUS_ROLLED_BACK) throw changed;
            }
        }
        throw new IllegalStateException("本企凭证归档候选已变化，请刷新后重试");
    }

    private static void trackVoucherAuditCompletion(java.util.concurrent.atomic.AtomicInteger outcome) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) { outcome.set(status); }
        });
    }

    private static boolean planHomeReview(VoucherBusinessScope scope, VoucherRecord row, VoucherAuditOperation operation,
        int version, HomeVoucherAuditMode mode) {
        if (mode == null) return false;
        AuditEventIdentity identity = scope == null ? null : voucherReviewAuditIdentity(operation, row.businessNo(), version);
        return planHomeVoucherAudit(scope, identity, mode);
    }

    private static boolean planHomeVoucherAudit(VoucherBusinessScope scope, AuditEventIdentity identity,
        HomeVoucherAuditMode mode) {
        if (mode.planning) {
            if (mode.checked) throw new IllegalStateException("本企凭证归档准备重复");
            mode.source = identity == null ? null : new HomeVoucherArchiveSource(scope, identity);
            mode.checked = true;
            return true;
        }
        var planned = mode.source;
        if (planned != null && (scope == null || planned.tenantId() != scope.getTenantId()
            || !planned.tenantCode().equals(scope.getTenantCode()))
            || !Objects.equals(identity, planned == null ? null : planned.identity())) {
            throw new BusinessException(2407, "凭证提交版本或审计来源已变化，请刷新后再操作", HttpStatus.CONFLICT);
        }
        return false;
    }

    private static final class HomeVoucherAuditMode {
        private boolean planning = true;
        private boolean checked;
        private HomeVoucherArchiveSource source;
        private HomeVoucherArchive archive;
    }

    /** 原本企写权限和锁定凭证已经核定，释放原锁后仅用于本次归档读取。 */
    public static final class HomeVoucherArchiveSource {
        private final AuditEventIdentity identity;
        private final long tenantId;
        private final String tenantCode;
        private final Thread owner = Thread.currentThread();
        private final org.springframework.security.core.context.SecurityContext security =
            org.springframework.security.core.context.SecurityContextHolder.getContext();
        private final org.springframework.security.core.Authentication authentication = security.getAuthentication();
        private final org.springframework.web.context.request.RequestAttributes request =
            org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();

        private HomeVoucherArchiveSource(VoucherBusinessScope scope, AuditEventIdentity identity) {
            scope.checkCurrentAction();
            this.tenantId = scope.getTenantId();
            this.tenantCode = scope.getTenantCode();
            this.identity = identity;
            requireCurrent();
        }

        public AuditEventIdentity identity() { requireCurrent(); return identity; }
        public long tenantId() { requireCurrent(); return tenantId; }
        public String tenantCode() { requireCurrent(); return tenantCode; }

        public void requireCurrent() {
            if (Thread.currentThread() != owner || org.springframework.security.core.context.SecurityContextHolder.getContext() != security
                || authentication == null || security.getAuthentication() != authentication || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof com.fms.security.JwtUserPrincipal principal) || principal.isCrossTenant()
                || !tenantCode.equals(principal.tenantCode()) || !tenantCode.equals(principal.homeTenantCode())
                || org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() != request
                || !(request instanceof org.springframework.web.context.request.ServletRequestAttributes servlet)
                || servlet.getRequest() == null) {
                throw new IllegalStateException("本企凭证归档来源已失效");
            }
        }
    }

    private static void recordReviewReturnDetails(ObjectNode snapshot, int submissionVersion, String reason) {
        var fields = (ObjectNode) snapshot.path("fields").path(VoucherAuditFieldCatalog.VOUCHER);
        fields.put("submissionVersion", submissionVersion);
        if (reason != null) fields.put("returnReason", reason);
    }

    public VoucherResponse post(long voucherId) {
        return runHomeVoucherAudit(mode -> post(voucherId, mode), true);
    }

    private VoucherResponse post(long voucherId, HomeVoucherAuditMode mode) {
        VoucherWriteContext writeContext = voucherForWrite(voucherId, VoucherBusinessAction.VOUCHER_POST);
        VoucherRecord current = writeContext.voucher();
        return withVoucherWriteScope(writeContext, VoucherBusinessAction.VOUCHER_POST, scope -> {
            ensureOriginalVoucherPeriodWritable(scope, writeContext, "记账", true);
            if (!"已审核".equals(current.status())) {
                throw new BusinessException(2408, "只有已复核凭证允许记账", HttpStatus.BAD_REQUEST);
            }
            if (scope == null && hasPostingEvidence(current)) {
                throw new BusinessException(2408, "凭证已存在记账事实，须按来源办理更正", HttpStatus.CONFLICT);
            }
            if (scope != null) {
                if (current.submissionVersion() <= 0 || current.reviewedBy() == null || current.reviewedBy().isBlank()
                    || current.reviewedAt() == null) {
                    throw new BusinessException(2408, "原复核事实待核实，暂不能记账", HttpStatus.CONFLICT);
                }
                validateStoredVoucherForTransition(current, AccountingBusinessAction.VOUCHER_POST);
            }
            externalVoucherPostingGuard.requirePostingAllowed(voucherId, current.tenantCode(),
                id -> isPostedVoucher(scope, id));
            if (mode != null) {
                AuditEventIdentity identity = scope == null ? null : voucherPostingAuditIdentity(current.businessNo());
                if (planHomeVoucherAudit(scope, identity, mode)) return current.toResponse();
            }
            VoucherRecord numbered = assignFormalNumber(scope, current);
            var pending = beginVoucherAudit(scope, mode == null ? null : mode.archive);
            VoucherRecord saved = persistVoucher(scope,
                numbered.withStatus("已记账", currentOperator()), false, false);
            updateVoucherLinkStatus(scope, voucherId, "POSTED");

            if (scope == null) {
                notifyVoucherCreator(saved, NoticeType.VOUCHER_POSTED, "voucher:" + saved.voucherId() + ":posted:" + saved.postedAt(),
                    "凭证已记账", "凭证 " + saved.formalNo() + " 已记账。");
            } else publishVoucherPosted(scope, saved);
            externalVoucherPostingGuard.afterPosted(voucherId, current.tenantCode(),
                id -> isPostedVoucher(scope, id));
            if (scope == null) auditService.record(current.tenantCode(), "记账", "凭证", String.valueOf(current.voucherId()), current.status(), saved.status() + "；" + saved.formalNo());
            else prepareVoucherAudit(pending, scope, VoucherAuditOperation.POST, current, saved);
            return saved.toResponse();
        });
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherResponse reversePost(long voucherId) {
        // 旧 Java 调用保留原权限和生命周期检查，取消状态回退能力。
        voucherForWrite(voucherId, VoucherBusinessAction.VOUCHER_POST);
        throw new BusinessException(2414, "记账结果不可撤回，请按原凭证来源办理更正", HttpStatus.CONFLICT);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherResponse voidVoucher(long voucherId) {
        VoucherWriteContext writeContext = voucherForWrite(voucherId, VoucherBusinessAction.VOUCHER_VOID);
        VoucherRecord current = writeContext.voucher();
        return withVoucherWriteScope(writeContext, VoucherBusinessAction.VOUCHER_VOID, scope -> {
            requireVoucherVoidAllowed(scope, writeContext);
            var pending = beginVoucherAudit(scope);
            VoucherRecord saved = persistVoucher(scope, current.voided(), false, false);
            if (scope == null) {
                updateVoucherLinkStatus(scope, voucherId, "VOIDED");
                auditService.record(current.tenantCode(), "作废凭证", "凭证", String.valueOf(current.voucherId()), current.status(), saved.status());
            } else {
                var links = businessVoucherLinkService.voidVoucherLinks(scope, voucherId);
                prepareVoucherAudit(pending, scope, VoucherAuditOperation.VOID, current, saved, null, links);
            }
            return saved.toResponse();
        });
    }

    /** 供已完成外部 API 鉴权的取消单据调用；不放宽手工凭证的用户权限。 */
    @Transactional
    public VoucherResponse voidFromExternal(long voucherId, String tenantCode) {
        VoucherRecord current = voucherForExternalWrite(voucherId, tenantCode);
        periodService.ensureAccountingMutationAllowed(current.tenantCode(), current.year(), current.month(), "外部作废凭证");
        requireDraftForVoid(current);
        VoucherRecord saved = voucherRepository.save(current.voided());
        updateVoucherLinkStatus((VoucherBusinessScope) null, voucherId, "VOIDED");
        auditService.record(current.tenantCode(), "外部作废凭证", "凭证", String.valueOf(current.voucherId()), current.status(), saved.status());
        return saved.toResponse();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherResponse voidFromExternal(VoucherWriteTarget target) {
        requireExternalWriteDependencies(target);
        long voucherId = requireExpectedVoucherId(target);
        ExternalVoucherWriteScope scope = tenantTableRouteService.currentExternalDocumentVoucherWrite(target);
        boolean auditDeferred = false;
        try {
            VoucherRecord current = externalVoucherForWrite(scope, voucherId);
            Long creatorBefore = externalVoucherCreator(scope, voucherId);
            periodService.ensureAccountingMutationAllowed(scope, current.year(), current.month(),
                "外部作废凭证");
            requireDraftForVoid(current);
            requirePostingHistoryKnown(current);
            var pending = externalVoucherAuditWriter.begin(scope, target);
            VoucherRecord saved = persistVoucher(scope, current.voided(), false, false);
            var link = updateVoucherLinkStatus(scope, voucherId, "VOIDED");
            VoucherRecord actual = requirePersistedVoucher(scope, saved);
            externalVoucherAuditWriter.append(pending, new ExternalVoucherAuditIntent(scope, target,
                TenantExternalVoucherAuditWriter.Operation.VOID, current, creatorBefore, actual,
                externalVoucherCreator(scope, actual.voucherId()), link));
            auditDeferred = true;
            return saved.toResponse();
        } finally {
            if (!auditDeferred) scope.close();
        }
    }

    public record VoucherDeleteImpact(String category, String disposition, Long count) { }

    public record VoucherDeleteBlocker(String category, String message) { }

    public record VoucherDeleteReference(String moduleCode, String objectType, Long count, String status, boolean blocking) { }

    public record VoucherDeletePrecheck(String voucherId, String businessNo, String status, boolean canDelete,
        String coverage, List<VoucherDeleteReference> references, List<VoucherDeleteImpact> impact,
        List<VoucherDeleteBlocker> blockers, String expectedImpact) { }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherDeletePrecheck deletePrecheck(long voucherId) {
        return inspectPermanentDelete(voucherId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void confirmPermanentDelete(long voucherId, String confirmed, String expectedImpact) {
        if (!"true".equals(confirmed) || expectedImpact == null || !expectedImpact.matches("[0-9a-f]{64}")) {
            throw new BusinessException(2422, "请先核对永久删除影响并明确确认", HttpStatus.BAD_REQUEST);
        }
        inspectPermanentDelete(voucherId);
        throw new BusinessException(2422, "当前永久删除条件未通过，请重新预检", HttpStatus.CONFLICT);
    }

    private VoucherDeletePrecheck inspectPermanentDelete(long voucherId) {
        if (voucherId <= 0) throw new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND);
        if (tenantTableRouteService == null || voucherCoreMapper == null || businessVoucherLinkService == null
            || entryTemplateSnapshots == null) {
            throw new TenantLifecycleFenceException("凭证永久删除固定读取依赖未就绪");
        }
        var action = VoucherBusinessAction.VOUCHER_DELETE_TARGET;
        VoucherWriteContext writeContext = voucherForWrite(voucherId, action);
        VoucherRecord current = writeContext.voucher();
        return withVoucherWriteScope(writeContext, action, scope -> {
            var blockers = new ArrayList<VoucherDeleteBlocker>();
            var references = new ArrayList<VoucherDeleteReference>();
            if (!"已作废".equals(current.status())) {
                blockers.add(new VoucherDeleteBlocker("STATUS", "只有已作废凭证可申请永久删除"));
            }
            if (hasPostingEvidence(current) || current.everPosted() == null) {
                blockers.add(new VoucherDeleteBlocker("POSTING_HISTORY", "凭证已有记账事实或原记账资格不可核实"));
            }
            if (!hasExactVoucherPeriod(scope, writeContext)) {
                blockers.add(new VoucherDeleteBlocker("PERIOD", "原凭证所属会计期间无法核实"));
            } else if (!periodService.canDeleteVoucherInPeriod(scope, voucherId, current.year(), current.month())) {
                blockers.add(new VoucherDeleteBlocker("PERIOD", "凭证所在会计期间当前不可写"));
            }
            if (current.businessNo() == null || current.businessNo().isBlank()
                || writeContext.draftRevision() == null || writeContext.draftRevision() < 1) {
                blockers.add(new VoucherDeleteBlocker("VOUCHER_IDENTITY", "永久业务编号或凭证修订不可核实"));
            }
            long businessLinks = businessVoucherLinkService.countForPermanentDelete(scope, voucherId);
            if (businessLinks > 0) {
                references.add(new VoucherDeleteReference("07", "BUSINESS_LINK", businessLinks, "PRESENT", true));
                blockers.add(new VoucherDeleteBlocker("BUSINESS_LINK", "已有业务关联，尚不能证明该关联已经合法退出"));
            }
            long correctionReferences = voucherCoreMapper.countCorrectionReferencesForPermanentDelete(scope, voucherId);
            if (correctionReferences > 0) {
                references.add(new VoucherDeleteReference("07", "CORRECTION_REFERENCE", correctionReferences, "PRESENT", true));
                blockers.add(new VoucherDeleteBlocker("CORRECTION_REFERENCE", "凭证关联更正记录，尚不能核实保留及退出资格"));
            }
            var templateSource = entryTemplateSnapshots.dispositionSource(scope, voucherId);
            boolean sourceBlocks = templateSource == SourceEvidence.BUSINESS_GENERATION || templateSource == SourceEvidence.UNKNOWN;
            if (templateSource != SourceEvidence.NONE) {
                boolean unknown = templateSource == SourceEvidence.UNKNOWN;
                references.add(new VoucherDeleteReference("07", "GENERATION_SNAPSHOT", unknown ? null : 1L,
                    unknown ? "UNKNOWN" : "PRESENT", sourceBlocks));
            }
            if (sourceBlocks) {
                blockers.add(new VoucherDeleteBlocker("GENERATION_SOURCE", "凭证生成来源仍需核实保留及退出资格"));
            }
            // 已读取的子行及关联只证明本域观察结果，其他所有者的引用与并发保护须逐项核实。
            blockers.add(new VoucherDeleteBlocker("FORMAL_PRINT", "尚不能核实正式打印记录和在途打印请求"));
            var voucherRow = voucherCoreMapper.findVoucherRow(scope, voucherId)
                .orElseThrow(() -> new TenantLifecycleFenceException("凭证附件所属凭证不可核实"));
            int attachments = voucherAttachments.activeAttachmentCount(scope, voucherRow);
            references.add(new VoucherDeleteReference("07", "ATTACHMENT_REFERENCE", (long) attachments,
                attachments == 0 ? "NONE" : "PRESENT", attachments > 0));
            if (attachments > 0) blockers.add(new VoucherDeleteBlocker("ATTACHMENT_REFERENCE", "须先合法解除该凭证的活动附件"));
            blockers.add(new VoucherDeleteBlocker("REFERENCE_COVERAGE", "尚不能核实所有适用的会计来源、历史结果及其他业务引用"));
            return new VoucherDeletePrecheck(Long.toString(voucherId), current.businessNo(), current.status(), false,
                "UNKNOWN", List.copyOf(references),
                permanentDeleteImpact(current, templateSource, businessLinks, correctionReferences),
                List.copyOf(blockers), null);
        });
    }

    private static List<VoucherDeleteImpact> permanentDeleteImpact(VoucherRecord current, SourceEvidence templateSource,
        long businessLinks, long correctionReferences) {
        var entries = current.entries() == null ? List.<VoucherEntryRecord>of() : current.entries();
        var combinations = entries.stream().filter(entry -> entry.combinations() != null)
            .flatMap(entry -> entry.combinations().stream()).toList();
        var impact = new ArrayList<VoucherDeleteImpact>(List.of(
            new VoucherDeleteImpact("VOUCHER", "DELETE", 1L),
            new VoucherDeleteImpact("ENTRIES", "DELETE", (long) entries.size()),
            new VoucherDeleteImpact("AUXILIARIES", "DELETE", entries.stream().filter(entry -> entry.auxiliaries() != null)
                .mapToLong(entry -> entry.auxiliaries().size()).sum()),
            new VoucherDeleteImpact("ENTRY_SOURCE_LINES", "DELETE", entries.stream().mapToLong(entry -> entry.sourceLineNos().size()).sum()),
            new VoucherDeleteImpact("COMBINATIONS", "DELETE", (long) combinations.size()),
            new VoucherDeleteImpact("COMBINATION_VALUES", "DELETE", combinations.stream().mapToLong(group -> group.items().size()).sum()),
            new VoucherDeleteImpact("AUDIT_HISTORY", "KEEP", null)));
        if (current.businessNo() != null && !current.businessNo().isBlank()) {
            impact.add(new VoucherDeleteImpact("BUSINESS_NUMBER", "KEEP", 1L));
        }
        if (businessLinks > 0) impact.add(new VoucherDeleteImpact("BUSINESS_LINK", "KEEP", businessLinks));
        if (correctionReferences > 0) impact.add(new VoucherDeleteImpact("CORRECTION_REFERENCE", "KEEP", correctionReferences));
        if (templateSource != SourceEvidence.NONE) {
            impact.add(new VoucherDeleteImpact("GENERATION_SNAPSHOT", "KEEP",
                templateSource == SourceEvidence.UNKNOWN ? null : 1L));
        }
        return List.copyOf(impact);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherResponse restoreVoucher(long voucherId) {
        VoucherWriteContext writeContext = voucherForWrite(voucherId, VoucherBusinessAction.VOUCHER_RESTORE);
        VoucherRecord current = writeContext.voucher();
        return withVoucherWriteScope(writeContext, VoucherBusinessAction.VOUCHER_RESTORE, scope -> {
            ensureOriginalVoucherPeriodWritable(scope, writeContext, "恢复作废凭证", true);
            if (!"已作废".equals(current.status())) {
                throw new BusinessException(2422, "只有已作废凭证允许恢复", HttpStatus.BAD_REQUEST);
            }
            if (hasPostingEvidence(current)) {
                throw new BusinessException(2422, "存在记账事实的凭证不可恢复为草稿", HttpStatus.CONFLICT);
            }
            Long observedRevision = null;
            if (scope != null) {
                requirePostingHistoryKnown(current);
                if (businessVoucherLinkService.hasReferenceForRestore(scope, voucherId)
                    || !Integer.valueOf(1).equals(writeContext.manualOriginVerified()) || entryTemplateSnapshots == null) {
                    throw restorableVoucherSourceConflict();
                }
                var templateSource = entryTemplateSnapshots.dispositionSource(scope, voucherId);
                if (templateSource != SourceEvidence.NONE && templateSource != SourceEvidence.ENTRY_TEMPLATE) {
                    throw restorableVoucherSourceConflict();
                }
                voucherCoreMapper.requireRestorableCorrectionDraft(scope, voucherId);
                observedRevision = requireDraftRevision(writeContext.draftRevision());
                if (observedRevision == Long.MAX_VALUE) throw draftRevisionConflict();
            }
            var pending = beginVoucherAudit(scope);
            VoucherRecord saved = persistVoucher(scope, current.restoredToDraft(), false, false);
            var link = updateVoucherLinkStatus(scope, voucherId, "DRAFT");
            if (scope != null && link != null) {
                throw restorableVoucherSourceConflict();
            }
            var response = saved.toResponse();
            if (observedRevision != null) {
                long actualRevision = requireDraftRevision(voucherCoreMapper.findVoucherRow(scope, voucherId).orElseThrow());
                if (actualRevision != observedRevision + 1) throw draftRevisionConflict();
                response = response.withDraftRevision(actualRevision);
            }
            if (scope == null) auditService.record(current.tenantCode(), "恢复作废凭证", "凭证", String.valueOf(current.voucherId()), current.status(), saved.status());
            else prepareVoucherAudit(pending, scope, VoucherAuditOperation.RESTORE, current, saved);
            return response;
        });
    }

    private static BusinessException restorableVoucherSourceConflict() {
        return new BusinessException(2422, "原凭证来源或关联资格不可核实，无法恢复", HttpStatus.CONFLICT);
    }

    /** 折旧撤销的原作废/红冲分支在同一事务拦截边界内完成。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public DepreciationVoucherCancellation cancelForDepreciation(long voucherId) {
        try {
            return new DepreciationVoucherCancellation(voucherId, voidVoucher(voucherId), DepreciationVoucherAction.VOID);
        } catch (PostedVoucherRequiresReversal expected) {
            return new DepreciationVoucherCancellation(voucherId, redReversal(voucherId), DepreciationVoucherAction.RED_REVERSAL);
        }
    }

    /** 核实折旧撤销能否直接作废，以及已有凭证的永久业务编号。 */
    public String depreciationVoidBusinessNo(AssetBusinessScope assetScope, long voucherId) {
        assetScope.checkCurrentAction();
        VoucherWriteContext writeContext = voucherForWrite(voucherId, VoucherBusinessAction.VOUCHER_VOID);
        VoucherRecord current = writeContext.voucher();
        if (!assetScope.getTenantCode().equals(current.tenantCode())) {
            throw new TenantLifecycleFenceException("折旧撤销凭证企业不一致");
        }
        try {
            return withVoucherWriteScope(writeContext, VoucherBusinessAction.VOUCHER_VOID, scope -> {
                requireVoucherVoidAllowed(scope, writeContext);
                return current.businessNo();
            });
        } catch (PostedVoucherRequiresReversal expected) {
            return null;
        }
    }

    private void requireVoucherVoidAllowed(VoucherBusinessScope scope, VoucherWriteContext writeContext) {
        VoucherRecord current = writeContext.voucher();
        ensureOriginalVoucherPeriodWritable(scope, writeContext, "作废凭证", false);
        requireDraftForVoid(current);
        if (scope != null) requirePostingHistoryKnown(current);
    }

    private void ensureOriginalVoucherPeriodWritable(VoucherBusinessScope scope, VoucherWriteContext context, String action,
        boolean openOnly) {
        if (scope != null && !hasExactVoucherPeriod(scope, context)) {
            throw new TenantLifecycleFenceException("原凭证所属会计期间无法核实");
        }
        VoucherRecord voucher = context.voucher();
        if (openOnly && scope != null) {
            periodService.ensureOpenVoucherPeriod(scope, voucher.year(), voucher.month(), action);
        } else {
            ensureVoucherMutationAllowed(scope, voucher.tenantCode(), voucher.year(), voucher.month(), action);
        }
    }

    private boolean hasExactVoucherPeriod(VoucherBusinessScope scope, VoucherWriteContext context) {
        VoucherRecord voucher = context.voucher();
        byte[] storedPeriodId = context.periodId();
        if (voucher.voucherDate() == null || voucher.voucherDate().getYear() != voucher.year()
            || voucher.voucherDate().getMonthValue() != voucher.month() || !VoucherFormalNumber.knownPeriodId(storedPeriodId)) {
            return false;
        }
        var ids = voucherCoreMapper.findFormalNumberPeriodIds(scope, voucher.year(), voucher.month());
        return ids != null && ids.size() == 1 && java.util.Arrays.equals(storedPeriodId, ids.getFirst());
    }

    /** 仅由锁后真实已记账状态、业务DML之前的作废校验发出。 */
    private static final class PostedVoucherRequiresReversal extends BusinessException {
        private PostedVoucherRequiresReversal() {
            super(2421, "已记账凭证须按来源办理更正", HttpStatus.BAD_REQUEST);
        }
    }

    private static void requireDraftForVoid(VoucherRecord voucher) {
        if ("已记账".equals(voucher.status())) throw new PostedVoucherRequiresReversal();
        if (!"草稿".equals(voucher.status()) || hasPostingEvidence(voucher)) {
            throw new BusinessException(2421, "只有未记账的草稿凭证允许作废，待复核或已复核凭证须先退回草稿", HttpStatus.BAD_REQUEST);
        }
    }

    private static boolean hasPostingEvidence(VoucherRecord voucher) {
        return Boolean.TRUE.equals(voucher.everPosted()) || voucher.postedAt() != null || voucher.postedBy() != null && !voucher.postedBy().isBlank()
            || voucher.sequenceNo() != null || voucher.formalNo() != null && !voucher.formalNo().isBlank();
    }

    private static void requirePostingHistoryKnown(VoucherRecord voucher) {
        if (voucher.everPosted() == null) throw unknownPostingHistory();
    }

    private static BusinessException unknownPostingHistory() {
        return new BusinessException(2408, "凭证的历史记账资格尚未核实", HttpStatus.CONFLICT);
    }

    public enum DepreciationVoucherAction { VOID, RED_REVERSAL }

    /** 仅由原作废或红冲写入及回读成功后的服务入口签发。 */
    public static final class DepreciationVoucherCancellation {
        private final VoucherResponse written;
        private final DepreciationVoucherAction operation;

        private DepreciationVoucherCancellation(long originalId, VoucherResponse written,
            DepreciationVoucherAction operation) {
            if (written == null || written.voucherId() <= 0 || operation == null
                || (operation == DepreciationVoucherAction.RED_REVERSAL
                    ? written.voucherId() == originalId || !"草稿".equals(written.status())
                    : written.voucherId() != originalId || !"已作废".equals(written.status()))) {
                throw new IllegalStateException("折旧凭证撤销写后事实不一致");
            }
            this.written = written;
            this.operation = operation;
        }

        public VoucherResponse written() { return written; }
        public DepreciationVoucherAction operation() { return operation; }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherResponse redReversal(long voucherId) {
        VoucherWriteContext writeContext = voucherForWrite(voucherId, VoucherBusinessAction.VOUCHER_CREATE);
        VoucherRecord current = writeContext.voucher();
        return withVoucherWriteScope(writeContext, VoucherBusinessAction.VOUCHER_CREATE, scope -> {
            ensureVoucherMutationAllowed(scope, current.tenantCode(), current.year(), current.month(), "红字冲销");
            if (!"已记账".equals(current.status())) {
                throw new BusinessException(2423, "只有已记账凭证允许红字冲销", HttpStatus.BAD_REQUEST);
            }
            boolean fixedWrite = scope != null;
            if (fixedWrite && current.voucherTypeId() == null) throw unresolvedNumberScope();
            if (!fixedWrite) requireLegacyReversalAllocationSupport(current);
            long nextVoucherId = fixedWrite ? 0 : voucherRepository.nextVoucherId();
            List<VoucherEntryRecord> reversedEntries = reversalEntries(current, nextVoucherId, fixedWrite);
            VoucherRecord reversal = new VoucherRecord(nextVoucherId, current.tenantCode(), current.year(),
                current.month(), current.versionCode(), current.voucherType(),
                fixedWrite ? "" : internalNo(current.tenantCode(), current.year(), current.month()), "",
                current.voucherDate(), "红字冲销：" + current.summary(), "红字冲销",
                reversalSourceNumber(current), "草稿", currentOperator(),
                "", "", LocalDateTime.now(), null, null, reversedEntries).withStableVoucherType(current.voucherTypeId());
            VoucherRecord numbered = scope == null ? reversal : reversal.withInternalNo(internalNo(scope,
                current.tenantCode(), current.year(), current.month()));
            var pending = beginVoucherAudit(scope);
            VoucherRecord saved = persistVoucher(scope, numbered, true, true, pending == null ? null : pending.creatorUserId());
            if (scope == null) auditService.record(current.tenantCode(), "红字冲销", "凭证", String.valueOf(current.voucherId()), current.internalNo(), saved.internalNo());
            else prepareVoucherAudit(pending, scope, VoucherAuditOperation.RED_REVERSAL, current, saved);
            return saved.toResponse(false);
        });
    }

    /** 已完成外部 API 鉴权的已记账单据取消专用红冲；原凭证保持已记账。 */
    @Transactional
    public VoucherResponse redReversalFromExternal(long voucherId, String tenantCode, String createdBy) {
        VoucherRecord current = voucherForExternalWrite(voucherId, tenantCode);
        requireLegacyReversalAllocationSupport(current);
        periodService.ensureAccountingMutationAllowed(current.tenantCode(), current.year(), current.month(), "外部红字冲销");
        if (!"已记账".equals(current.status())) {
            throw new BusinessException(2423, "只有已记账凭证允许红字冲销", HttpStatus.BAD_REQUEST);
        }
        long nextVoucherId = voucherRepository.nextVoucherId();
        List<VoucherEntryRecord> reversedEntries = reversalEntries(current, nextVoucherId, false);
        VoucherRecord reversal = new VoucherRecord(nextVoucherId, current.tenantCode(), current.year(), current.month(), current.versionCode(),
            current.voucherType(), internalNo(current.tenantCode(), current.year(), current.month()), "", current.voucherDate(),
            "红字冲销：" + current.summary(), "红字冲销", reversalSourceNumber(current), "草稿",
            createdBy, "", "", LocalDateTime.now(), null, null, reversedEntries);
        VoucherRecord saved = voucherRepository.save(reversal);
        auditService.record(current.tenantCode(), "外部红字冲销", "凭证", String.valueOf(current.voucherId()), current.internalNo(), saved.internalNo());
        return saved.toResponse();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherResponse redReversalFromExternal(VoucherWriteTarget target, String createdBy) {
        requireExternalWriteDependencies(target);
        long voucherId = requireExpectedVoucherId(target);
        ExternalVoucherWriteScope scope = tenantTableRouteService.currentExternalDocumentVoucherWrite(target);
        boolean auditDeferred = false;
        try {
            VoucherRecord current = externalVoucherForWrite(scope, voucherId);
            Long creatorBefore = externalVoucherCreator(scope, voucherId);
            periodService.ensureAccountingMutationAllowed(scope, current.year(), current.month(),
                "外部红字冲销");
            if (!"已记账".equals(current.status())) {
                throw new BusinessException(2423, "只有已记账凭证允许红字冲销", HttpStatus.BAD_REQUEST);
            }
            List<VoucherEntryRecord> reversedEntries = reversalEntries(current, 0, true);
            if (current.voucherTypeId() == null) throw unresolvedNumberScope();
            VoucherRecord reversal = new VoucherRecord(0, current.tenantCode(), current.year(), current.month(),
                current.versionCode(), current.voucherType(), "", "", current.voucherDate(),
                "红字冲销：" + current.summary(), "红字冲销",
                reversalSourceNumber(current), "草稿", createdBy,
                "", "", LocalDateTime.now(), null, null, reversedEntries).withStableVoucherType(current.voucherTypeId());
            var pending = externalVoucherAuditWriter.begin(scope, target);
            VoucherRecord saved = persistVoucher(scope,
                reversal.withInternalNo(internalNo(scope, current.tenantCode(), current.year(), current.month())),
                true, true, scope.auditIdentity().operatorUserId(), true);
            VoucherRecord actual = requirePersistedVoucher(scope, saved);
            requireExternalCreator(scope, actual.voucherId());
            externalVoucherAuditWriter.append(pending, new ExternalVoucherAuditIntent(scope, target,
                TenantExternalVoucherAuditWriter.Operation.RED_REVERSAL, current, creatorBefore, actual,
                externalVoucherCreator(scope, actual.voucherId())));
            auditDeferred = true;
            return saved.toResponse();
        } finally {
            if (!auditDeferred) scope.close();
        }
    }

    private List<VoucherEntryRecord> reversalEntries(VoucherRecord original, long newVoucherId, boolean fixedWrite) {
        if (original.entries() == null || original.entries().isEmpty()) {
            throw new BusinessException(2423, "红冲原凭证的分录来源无法核实", HttpStatus.CONFLICT);
        }
        List<VoucherEntryRecord> reversed = new ArrayList<>();
        for (var entry : original.entries()) {
            List<VoucherEntryCombination> combinations = null;
            if (entry.combinations() != null) {
                combinations = entry.combinations().stream()
                    .map(group -> new VoucherEntryCombination(group.credit(), group.debit(), group.items()))
                    .toList();
            }
            reversed.add(new VoucherEntryRecord(fixedWrite ? 0 : voucherRepository.nextEntryId(), newVoucherId,
                entry.lineNo(), entry.subjectCode(), entry.subjectName(), "红字冲销：" + original.internalNo(),
                entry.creditAmount(), entry.debitAmount(), entry.auxiliaries(), entry.cashFlowItemKey(), entry.sourceLineNo(),
                entry.sourceAggregationKey(), entry.sourceRuleEntrySequence(), entry.sourceLineNos(), combinations));
        }
        return List.copyOf(reversed);
    }

    public VoucherFileResponse template(String format) {
        List<List<String>> rows = List.of(
            voucherImportHeaders(),
            List.of("G001", "L001", "2026-01-10", "GL", "收到投资款", "INV-001", "1001", "收到投资款", "1000.00", "0.00",
                "[{\"debit\":\"1000.00\",\"credit\":\"0.00\",\"items\":[]}]"),
            List.of("G001", "L002", "2026-01-10", "GL", "收到投资款", "INV-001", "4001", "收到投资款", "0.00", "1000.00", "")
        );
        if (isExcel(format)) {
            return new VoucherFileResponse(
                "voucher-template.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                VoucherXlsxSupport.toBase64Workbook(rows)
            );
        }
        return new VoucherFileResponse(
            "voucher-template.csv",
            "text/csv;charset=utf-8",
            csvRows(rows)
        );
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherFileResponse export(String tenantCode, int year, Integer month, String format, List<Long> voucherIds) {
        requireVoucherExportSources();
        ensureCurrentTenant(tenantCode);
        try (VoucherBusinessScope scope = tenantTableRouteService.currentVoucherBusiness(
                tenantCode, VoucherBusinessAction.VOUCHER_EXPORT)) {
            return exportSelectedInScope(scope, year, month, format, voucherIds).file();
        }
    }

    record ExportTarget(String voucherId, String businessNo, String status, String internalNo, String formalNo,
        Integer sourceVersion, String draftRevision, FieldAccessLevel debit, FieldAccessLevel credit) {
        boolean mayDeliverTo(ExportTarget current) {
            return voucherId.equals(current.voucherId) && Objects.equals(businessNo, current.businessNo)
                && current.debit.maximum(debit) == current.debit && current.credit.maximum(credit) == current.credit;
        }
    }

    record FrozenSelectedExport(VoucherFileResponse file, List<ExportTarget> targets) {}

    private record SelectedExportRows(Map<Long, VoucherCoreRow.Voucher> rows,
        Map<Long, RoleFieldPermissionPolicy> fields, List<ExportTarget> targets) {}

    FrozenSelectedExport exportSelectedInScope(VoucherBusinessScope scope, int year, Integer month,
        String format, List<Long> voucherIds) {
        requireVoucherExportSources();
        boolean excel = isExcel(format);
        if (!excel && !"csv".equalsIgnoreCase(format)) {
            throw new BusinessException(4001, "请选择 Excel 或 CSV", HttpStatus.BAD_REQUEST);
        }
        var fieldFacts = voucherFieldPermissions.readCurrentVoucherExportFieldFacts(scope, voucherSessions);
        var selected = readSelectedExportRows(scope, year, month, voucherIds, fieldFacts);
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("内部编号", "正式编号", "状态", "凭证日期", "凭证字", "摘要", "来源", "来源单号", "科目编码", "科目名称", "分录摘要", "借方金额", "贷方金额", "辅助核算"));
        appendFixedTableExportRows(rows, scope, voucherIds, selected);
        String suffix = excel ? "xlsx" : "csv";
        String periodPart = month == null ? "-all" : String.format(java.util.Locale.ROOT, "%02d", month);
        String fileName = "vouchers-" + scope.getTenantCode() + "-" + year + periodPart + "." + suffix;
        if (!excel) requireSafeVoucherCsv(rows);
        String content = excel ? VoucherXlsxSupport.toBase64Workbook(rows) : csvRows(rows);
        var current = voucherFieldPermissions.readCurrentVoucherExportFieldFacts(scope, voucherSessions);
        if (!fieldFacts.grant().equals(current.grant()) || !fieldFacts.rules().equals(current.rules())) {
            throw selectedVoucherExportDenied();
        }
        scope.requireFieldReadSession(voucherSessions, VoucherBusinessAction.VOUCHER_EXPORT);
        return new FrozenSelectedExport(new VoucherFileResponse(fileName, excel
            ? "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            : "text/csv;charset=utf-8", content), selected.targets());
    }

    List<ExportTarget> currentExportTargets(VoucherBusinessScope scope, int year, Integer month, List<Long> voucherIds) {
        requireVoucherExportSources();
        var fieldFacts = voucherFieldPermissions.readCurrentVoucherExportFieldFacts(scope, voucherSessions);
        var targets = readSelectedExportRows(scope, year, month, voucherIds, fieldFacts).targets();
        scope.requireFieldReadSession(voucherSessions, VoucherBusinessAction.VOUCHER_EXPORT);
        return targets;
    }

    private void requireVoucherExportSources() {
        if (tenantTableRouteService == null || voucherCoreMapper == null || voucherFieldPermissions == null || voucherSessions == null) {
            throw new IllegalStateException("凭证导出字段权限来源未装配");
        }
    }

    private SelectedExportRows readSelectedExportRows(VoucherBusinessScope scope, int year, Integer month,
        List<Long> voucherIds, com.fms.auth.CurrentTenantFieldPermissionReader.CurrentHomeFieldFacts fieldFacts) {
        if (voucherIds == null || voucherIds.isEmpty()
            || voucherIds.stream().anyMatch(id -> id == null || id <= 0)
            || new HashSet<>(voucherIds).size() != voucherIds.size()) {
            throw new BusinessException(4001, "请选择不同的有效凭证", HttpStatus.BAD_REQUEST);
        }
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        Set<Long> selectedIds = Set.copyOf(voucherIds);
        String resource = VoucherAuditFieldCatalog.ENTRY;
        Set<String> amountFields = VoucherAuditFieldCatalog.configurableSensitiveFields(resource);
        Map<Long, VoucherCoreRow.Voucher> selectedRows = new LinkedHashMap<>();
        Map<Long, RoleFieldPermissionPolicy> fieldsByVoucher = new LinkedHashMap<>();
        for (VoucherCoreRow.Voucher voucher : voucherCoreMapper.findSelectedVoucherRows(scope, year, month, voucherIds)) {
            if (!selectedIds.contains(voucher.voucherId) || selectedRows.putIfAbsent(voucher.voucherId, voucher) != null) {
                throw new TenantLifecycleFenceException("选中凭证导出目标无法核实");
            }
            Set<Long> roles = applicableVoucherRoles(fieldFacts.grant(), principal, voucher.creatorUserId);
            if (roles.isEmpty()) throw selectedVoucherExportDenied();
            fieldsByVoucher.put(voucher.voucherId, RoleFieldPermissionPolicy.resolve(resource, roles, amountFields, fieldFacts.rules()));
        }
        if (!selectedRows.keySet().equals(selectedIds)) throw selectedVoucherExportDenied();
        var targets = voucherIds.stream().map(id -> {
            var voucher = selectedRows.get(id);
            var fields = fieldsByVoucher.get(id);
            return new ExportTarget(Long.toString(id), voucher.businessNo, voucher.status, voucher.internalNo,
                voucher.formalNo, voucher.sourceVersion, Objects.toString(voucher.draftRevision, null),
                exportVisibility(fields.access("debitAmount")), exportVisibility(fields.access("creditAmount")));
        }).toList();
        return new SelectedExportRows(selectedRows, fieldsByVoucher, targets);
    }

    private static FieldAccessLevel exportVisibility(FieldAccessLevel level) {
        return level == FieldAccessLevel.EDIT ? FieldAccessLevel.READ : level;
    }

    private void appendFixedTableExportRows(List<List<String>> rows, VoucherBusinessScope scope,
        List<Long> voucherIds, SelectedExportRows selected) {
        List<VoucherCoreRow.Entry> entries = voucherCoreMapper.findEntryRows(scope, voucherIds);
        Map<Long, List<VoucherCoreRow.Entry>> entriesByVoucher = new LinkedHashMap<>();
        for (VoucherCoreRow.Entry entry : entries) {
            entriesByVoucher.computeIfAbsent(entry.voucherId, ignored -> new ArrayList<>()).add(entry);
        }
        List<Long> entryIds = entries.stream().map(entry -> entry.entryId).toList();
        Map<Long, List<VoucherEntryAuxiliaryRecord>> auxiliariesByEntry = new LinkedHashMap<>();
        for (VoucherCoreRow.EntryAuxiliary auxiliary : voucherCoreMapper.findEntryAuxiliaryRows(scope, entryIds)) {
            auxiliariesByEntry.computeIfAbsent(auxiliary.entryId, ignored -> new ArrayList<>())
                .add(new VoucherEntryAuxiliaryRecord(auxiliary.dimCode, auxiliary.dimName,
                    auxiliary.valueCode, auxiliary.valueName));
        }
        for (Long voucherId : voucherIds) {
            VoucherCoreRow.Voucher voucher = selected.rows().get(voucherId);
            RoleFieldPermissionPolicy fields = selected.fields().get(voucher.voucherId);
            List<VoucherCoreRow.Entry> voucherEntries = entriesByVoucher.getOrDefault(voucher.voucherId, List.of());
            if (storedFlag(voucher.entriesIsNull, "entries_is_null") || voucherEntries.isEmpty()) {
                throw new TenantLifecycleFenceException("选中凭证的分录无法核实");
            }
            for (VoucherCoreRow.Entry entry : voucherEntries) {
                List<VoucherEntryAuxiliaryRecord> auxiliaryRows = auxiliariesByEntry
                    .getOrDefault(entry.entryId, List.of());
                boolean auxiliariesAreNull = storedFlag(entry.auxiliariesIsNull, "auxiliaries_is_null");
                if (auxiliariesAreNull && !auxiliaryRows.isEmpty()) {
                    throw new IllegalStateException("凭证辅助项NULL标志与子行不一致");
                }
                List<VoucherEntryAuxiliaryRecord> auxiliaries = auxiliariesAreNull ? null : auxiliaryRows;
                rows.add(List.of(
                    exportText(voucher.internalNo), exportText(voucher.formalNo), exportText(voucher.status),
                    voucher.voucherDate == null ? "" : voucher.voucherDate.toString(),
                    exportText(voucher.voucherType), exportText(voucher.summary), exportText(voucher.source),
                    exportText(voucher.sourceNo), exportText(entry.subjectCode), exportText(entry.subjectName),
                    exportText(entry.summary), exportAmount(entry.debitAmount, fields.access("debitAmount")),
                    exportAmount(entry.creditAmount, fields.access("creditAmount")),
                    formatAuxiliaries(auxiliaries)
                ));
            }
        }
    }

    private static BusinessException selectedVoucherExportDenied() {
        return new BusinessException(3001, "所选凭证中有当前不可导出的记录，请重新选择", HttpStatus.FORBIDDEN);
    }

    private static void requireSafeVoucherCsv(List<List<String>> rows) {
        for (var row : rows) {
            for (int index = 0; index < row.size(); index++) {
                if (index == 11 || index == 12) continue;
                String value = row.get(index);
                if (!value.equals(CsvRecords.spreadsheetText(value))) {
                    throw new BusinessException(4001, "所选凭证含无法安全按原文导出的 CSV 字段，请选择 Excel", HttpStatus.BAD_REQUEST);
                }
            }
        }
    }

    private static String exportText(String value) {
        return value == null ? "" : value;
    }

    private static String exportAmount(BigDecimal value, FieldAccessLevel access) {
        if (value == null) return "";
        return switch (access) {
            case HIDDEN -> "";
            case MASKED -> "***";
            case READ, EDIT -> value.toPlainString();
        };
    }

    private List<VoucherRecord> vouchersForRange(String tenantCode, int year, Integer month) {
        if (month != null) {
            return voucherRepository.findByTenantAndPeriod(tenantCode, year, month);
        }
        return voucherRepository.findByTenant(tenantCode).stream()
            .filter(record -> record.year() == year)
            .toList();
    }

    public VoucherImportBatchResult submitVoucherImport(String tenantCode, int year, int month, String requestKey,
        String templateVersion, VoucherImportFile.Format format, byte[] content) {
        return submitVoucherImport(tenantCode, year, month, requestKey, templateVersion, format, content, null);
    }

    // 旧服务调用是一次提交。所有公开 HTTP 入口都使用调用方的原键。
    public VoucherImportResult importExcel(String tenant, int year, int month, byte[] content) {
        return singleImport(tenant, year, month, VoucherImportFile.Format.XLSX, content);
    }

    public VoucherImportResult importCsv(String tenant, int year, int month, byte[] content) {
        return singleImport(tenant, year, month, VoucherImportFile.Format.CSV, content);
    }

    public VoucherImportResult pasteCsv(VoucherPasteRequest request) {
        return singleImport(request.tenantCode(), request.year(), request.month(), VoucherImportFile.Format.PASTE,
            VoucherImportFile.pasteBytes(request.content()));
    }

    private VoucherImportResult singleImport(String tenant, int year, int month, VoucherImportFile.Format format, byte[] content) {
        var attempt = new java.util.concurrent.atomic.AtomicReference<VoucherImportResult>();
        var receipt = submitVoucherImport(tenant, year, month, java.util.UUID.randomUUID().toString(),
            VoucherImportFile.VERSION, format, content, attempt::set);
        if (Status.PROCESSING.name().equals(receipt.status())) throw new BusinessException(2433,
            "凭证导入结果待确认，请按原批次 " + receipt.batchId() + " 查询", HttpStatus.SERVICE_UNAVAILABLE);
        List<VoucherResponse> submitted = attempt.get() == null ? List.of() : attempt.get().importedVouchers();
        if (!submitted.stream().map(v -> Long.toString(v.voucherId())).toList().equals(receipt.voucherIds())) {
            throw new IllegalStateException("凭证导入本次返回与提交的原结果不符");
        }
        return new VoucherImportResult(receipt.successCount(), receipt.failureCount(), receipt.errors(), submitted,
            receipt.validatedGroupCount(), receipt.validatedRowCount(), receipt.importedRowCount());
    }

    private VoucherImportBatchResult submitVoucherImport(String tenantCode, int year, int month, String requestKey,
        String templateVersion, VoucherImportFile.Format format, byte[] content,
        java.util.function.Consumer<VoucherImportResult> captureAttempt) {
        rejectImportInsideTransaction();
        if (requestKey == null || requestKey.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(requestKey)
            || requestKey.getBytes(StandardCharsets.UTF_8).length > 256 || templateVersion == null || templateVersion.isBlank()) {
            throw new BusinessException(2433, "须提供有效的原导入请求编号和当前模板版本", HttpStatus.BAD_REQUEST);
        }
        if (!VoucherPeriodInput.isDatedYear(year) || !VoucherPeriodInput.isMonth(month)) {
            throw new BusinessException(2434, "导入期间须为1000至9999年的自然月", HttpStatus.BAD_REQUEST);
        }
        var target = responseJson.createObjectNode().put("year", year).put("month", month);
        byte[] parameters = target.deepCopy().put("format", format.name()).put("templateVersion", templateVersion)
            .toString().getBytes(StandardCharsets.UTF_8);
        byte[] digest = BusinessImportBatchStore.contentDigest(content);
        // 先提交原键、文件身份和期间，解析或创建中断后仍能定位同一批次。
        long batchId = voucherImportTransaction(tenantCode, () -> withVoucherWriteScope(tenantCode,
            VoucherBusinessAction.VOUCHER_IMPORT, scope -> voucherImportBatches.acceptVoucherBatch(scope, requestKey,
                parameters, digest, templateVersion, VoucherImportFile.VERSION, target.toString()).header().id()));
        var receipt = new VoucherImportReceipt(responseJson);
        var file = new VoucherImportFile();
        try {
            voucherImportTransaction(tenantCode, () -> {
                var original = readImportReceipt(tenantCode, batchId, receipt);
                if (!Status.PROCESSING.name().equals(original.status())) return null;
                List<CsvRecords.NumberedRow> rows;
                try {
                    rows = file.read(content, format, voucherImportHeaders().size());
                    validateImportFileLayout(rows);
                } catch (BusinessException problem) {
                    if (problem.status() != HttpStatus.BAD_REQUEST) throw problem;
                    var error = new VoucherImportError(0, problem.getMessage());
                    var failed = new VoucherImportResult(0, 1, List.of(error), List.of(), 0, 0, 0);
                    finishImport(tenantCode, batchId, receipt, file, failed, Status.FAILED);
                    return null;
                }
                var result = importRows(tenantCode, year, month, rows, file);
                if (!result.errors().isEmpty()) throw new RejectedImportRows(result);
                // 所有草稿和审计沿原创建链，与组结果及批次终态一起提交。
                finishImport(tenantCode, batchId, receipt, file, result, Status.COMPLETED);
                if (captureAttempt != null) captureAttempt.accept(result);
                return null;
            });
        } catch (RejectedImportRows rejected) {
            recordRejectedImport(tenantCode, batchId, receipt, file, rejected.result);
        } catch (BusinessException rejected) {
            if (!importValidationError(rejected)) throw rejected;
            recordRejectedImport(tenantCode, batchId, receipt, file, file.rejection(rejected.getMessage()));
        } catch (org.springframework.dao.DataAccessException | org.springframework.transaction.TransactionException unknown) {
            // 事务响应可能在提交后丢失。独立事务只读取原批次，绝不据异常补写组或失败状态。
            return getVoucherImport(tenantCode, batchId);
        }
        return getVoucherImport(tenantCode, batchId);
    }

    private static boolean importValidationError(BusinessException problem) {
        return problem.status() == HttpStatus.BAD_REQUEST || problem.status() == HttpStatus.NOT_FOUND
            || problem.status() == HttpStatus.CONFLICT;
    }

    private static final class RejectedImportRows extends RuntimeException {
        private final VoucherImportResult result;
        private RejectedImportRows(VoucherImportResult result) { this.result = result; }
    }

    private void recordRejectedImport(String tenantCode, long batchId, VoucherImportReceipt receipt,
        VoucherImportFile file, VoucherImportResult rejected) {
        // 校验依赖可能已标记回滚。只在业务事务已退出且原批仍无提交时，独立保存零入库的确定错误。
        voucherImportTransaction(tenantCode, () -> {
            if (Status.PROCESSING.name().equals(readImportReceipt(tenantCode, batchId, receipt).status())) {
                finishImport(tenantCode, batchId, receipt, file, rejected, Status.COMPLETED_WITH_ERRORS);
            }
            return null;
        });
    }

    public VoucherImportBatchResult getVoucherImport(String tenantCode, long batchId) {
        rejectImportInsideTransaction();
        return voucherImportTransaction(tenantCode, () -> readImportReceipt(tenantCode, batchId, new VoucherImportReceipt(responseJson)));
    }

    private VoucherImportBatchResult readImportReceipt(String tenantCode, long batchId, VoucherImportReceipt receipt) {
        return withVoucherWriteScope(tenantCode, VoucherBusinessAction.VOUCHER_IMPORT, scope -> {
            var batch = voucherImportBatches.voucherBatch(scope, batchId);
            var result = receipt.read(batch);
            // 回查只揭示原请求收据。已提交凭证的定位仍受当前导入动作和实际创建人范围约束。
            var facts = permissionService.currentHomeFacts(tenantCode);
            var grant = facts.forAction("voucher:import").orElseThrow(VoucherService::importForbidden);
            if (!Objects.equals(facts.userId(), batch.header().actorUserId()) || !tenantCode.equals(facts.homeTenantCode())) {
                throw importForbidden();
            }
            boolean all = grant.grantingRoles().stream().anyMatch(role -> role.dataScope() == com.fms.role.DataScope.ALL);
            if (!all && grant.grantingRoles().stream().noneMatch(role -> role.dataScope() == com.fms.role.DataScope.SELF)) {
                throw importForbidden();
            }
            for (String id : result.voucherIds()) {
                var row = voucherCoreMapper.findVoucherRow(scope, Long.parseLong(id)).orElseThrow(VoucherService::importForbidden);
                if (!all && !Objects.equals(row.creatorUserId, facts.userId())) throw importForbidden();
            }
            scope.checkCurrentAction();
            return result;
        });
    }

    private static BusinessException importForbidden() {
        return new BusinessException(3001, "无权读取该凭证导入结果", HttpStatus.FORBIDDEN);
    }

    private void finishImport(String tenantCode, long id, VoucherImportReceipt receipt, VoucherImportFile file,
        VoucherImportResult result, Status state) {
        withVoucherWriteScope(tenantCode, VoucherBusinessAction.VOUCHER_IMPORT, scope -> {
            receipt.finish(voucherImportBatches.voucherBatch(scope, id), state, result, file);
            return null;
        });
    }

    private <T> T voucherImportTransaction(String tenantCode, java.util.function.Supplier<T> operation) {
        return voucherItemTransaction.execute(status -> {
            ensureCurrentTenant(tenantCode);
            lifecycleWriteGuard.lockForExclusiveEnabledTenant(tenantCode);
            return operation.get();
        });
    }

    private void validateImportFileLayout(List<CsvRecords.NumberedRow> rows) {
        if (rows.isEmpty() || !voucherImportHeaders().equals(rows.getFirst().cells())) {
            throw new BusinessException(2433, "请使用带分组、来源行和凭证类型编码的当前导入模板", HttpStatus.BAD_REQUEST);
        }
        if (rows.stream().skip(1).allMatch(row -> isBlankRow(row.cells()))) {
            throw new BusinessException(2433, "导入文件没有凭证分录", HttpStatus.BAD_REQUEST);
        }
    }

    private VoucherImportResult importRows(String tenantCode, int year, int month, List<CsvRecords.NumberedRow> rows,
        VoucherImportFile file) {
        Map<String, List<ImportVoucherRow>> grouped = new LinkedHashMap<>();
        Set<String> invalidGroups = new HashSet<>();
        Map<String, VoucherImportError> sourceLines = new LinkedHashMap<>();
        List<VoucherImportError> errors = new ArrayList<>();
        for (int index = 1; index < rows.size(); index++) {
            List<String> row = rows.get(index).cells();
            if (isBlankRow(row)) {
                continue;
            }
            int rowNumber = rows.get(index).rowNumber();
            String groupNo = VoucherImportFile.rawCell(row, 0);
            String sourceLineNo = VoucherImportFile.rawCell(row, 1);
            file.observe(groupNo, rowNumber, sourceLineNo);
            try {
                if (!sourceLineNo.isEmpty()) {
                    var duplicate = new VoucherImportError(rowNumber, "来源行编号在本文件中重复", groupNo, sourceLineNo);
                    var earlier = sourceLines.putIfAbsent(sourceLineNo, duplicate);
                    if (earlier != null) {
                        if (invalidGroups.add(earlier.importGroupNo())) errors.add(earlier);
                        throw new BusinessException(2435, "来源行编号在本文件中重复", HttpStatus.BAD_REQUEST);
                    }
                }
                ImportVoucherRow parsed = parseImportRow(row, rowNumber);
                if (parsed.year() != year || parsed.month() != month) {
                    throw new BusinessException(2434, "凭证日期必须属于当前导入期间", HttpStatus.BAD_REQUEST);
                }
                grouped.computeIfAbsent(groupNo, ignored -> new ArrayList<>()).add(parsed);
            } catch (BusinessException exception) {
                invalidGroups.add(groupNo);
                errors.add(new VoucherImportError(rowNumber, exception.getMessage(), groupNo, sourceLineNo));
            } catch (java.time.format.DateTimeParseException exception) {
                invalidGroups.add(groupNo);
                errors.add(new VoucherImportError(rowNumber, "凭证日期须使用 YYYY-MM-DD 格式", groupNo, sourceLineNo));
            }
        }
        var groups = List.copyOf(grouped.values());
        if (groups.isEmpty()) return new VoucherImportResult(0, errors.size(), List.copyOf(errors), List.of(), 0, 0, 0);
        return importVoucherGroups(tenantCode, year, month, groups, errors, invalidGroups, file);
    }

    private TransactionTemplate requiredTransaction(PlatformTransactionManager transactionManager) {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return transaction;
    }

    private void rejectImportInsideTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("凭证导入不能在已有事务中调用");
        }
    }

    private VoucherImportResult importVoucherGroups(String tenantCode, int year, int month,
        List<List<ImportVoucherRow>> groups, List<VoucherImportError> errors, Set<String> invalidGroups, VoucherImportFile file) {
        VoucherYearBinding binding = resolveVoucherYear(tenantCode, year, AccountingBusinessAction.VOUCHER_IMPORT);
        try (var read = tenantTableRouteService.currentAccountingBusinessRead(binding.route(), binding.action(), binding.year())) {
            return validateAndImportVoucherGroups(tenantCode, year, month, groups, errors, binding, read, invalidGroups, file);
        }
    }

    private VoucherImportResult validateAndImportVoucherGroups(String tenantCode, int year, int month,
        List<List<ImportVoucherRow>> groups, List<VoucherImportError> errors, VoucherYearBinding binding,
        AccountingBusinessReadScope read, Set<String> invalidGroups, VoucherImportFile file) {
        var valid = new ArrayList<ValidatedVoucherImportGroup>();
        int validatedRows = withVoucherWriteScope(tenantCode, VoucherBusinessAction.VOUCHER_IMPORT, scope -> {
            if (scope == null) periodService.ensureAccountingMutationAllowed(tenantCode, year, month, "导入凭证");
            else periodService.ensureOpenVoucherPeriod(scope, year, month, "导入凭证");
            LocalDate businessDate = LocalDate.now(BUSINESS_ZONE);
            LocalDate latestClosedEnd = scope == null ? null : voucherCoreMapper.findLatestClosedPeriodEnd(scope);
            int validated = 0;
            for (var rows : groups) {
                var first = rows.getFirst();
                boolean consistent = true;
                for (var row : rows) {
                    if (first.voucherDate().equals(row.voucherDate()) && first.voucherTypeId().equals(row.voucherTypeId())
                        && first.summary().equals(row.summary()) && first.sourceNo().equals(row.sourceNo())) continue;
                    errors.add(importError(row, "同组的日期、凭证类型、摘要及来源单号必须一致"));
                    consistent = false;
                }
                if (!consistent) continue;
                try {
                    requireVoucherDateWithinBusinessWindow(first.voucherDate(), businessDate, latestClosedEnd, "导入");
                    String word = scope == null
                        ? voucherRepository.findType(tenantCode, first.voucherTypeId()).filter(VoucherTypeRecord::enabled)
                            .orElseThrow(VoucherService::unresolvedNumberScope).voucherWord()
                        : voucherCoreMapper.findTypeRow(scope, first.voucherTypeId())
                            .filter(type -> first.voucherTypeId().equals(type.typeCode) && Integer.valueOf(1).equals(type.enabled))
                            .orElseThrow(VoucherService::unresolvedNumberScope).voucherWord;
                    if (word == null || word.isBlank()) throw unresolvedNumberScope();
                    var request = toImportCreateRequest(tenantCode, year, month, word, rows);
                    String versionCode = binding == null ? resolveVersionCode(request) : resolveVersionCode(request, binding.year());
                    List<VoucherEntryRecord> entries = new ArrayList<>();
                    for (int index = 0; index < rows.size(); index++) {
                        try {
                            entries.add(buildEntry(request, versionCode, 0, false, false, read, index, false));
                            file.rowValidated(rows.get(index).rowNumber());
                            validated++;
                        } catch (BusinessException exception) {
                            if (!importValidationError(exception)) throw exception;
                            errors.add(importError(rows.get(index), exception.getMessage()));
                        }
                    }
                    if (entries.size() != rows.size() || invalidGroups.contains(first.importGroupNo())) continue;
                    validateEntryCount(request.entries());
                    validateBalance(entries);
                    valid.add(new ValidatedVoucherImportGroup(request, validatedDraft(request, currentOperator(), versionCode, entries)));
                    file.groupValidated(first.importGroupNo());
                } catch (BusinessException exception) {
                    if (!importValidationError(exception)) throw exception;
                    errors.add(importError(first, exception.getMessage()));
                }
            }
            return validated;
        });
        if (!errors.isEmpty()) {
            return new VoucherImportResult(0, errors.size(), List.copyOf(errors), List.of(), valid.size(), validatedRows, 0);
        }
        var imported = new ArrayList<VoucherResponse>();
        for (var group : valid) {
            var request = group.request();
            var response = read == null
                ? createInternal(request, currentOperator(), false, VoucherBusinessAction.VOUCHER_IMPORT, null)
                : withVoucherWriteScope(tenantCode, VoucherBusinessAction.VOUCHER_IMPORT,
                    scope -> persistFixedDraft(request, group.prepared(), binding, read, scope, null, null).toResponse());
            imported.add(response);
        }
        return new VoucherImportResult(imported.size(), 0, List.of(), List.copyOf(imported), valid.size(), validatedRows, validatedRows);
    }

    private static VoucherImportError importError(ImportVoucherRow row, String message) {
        return new VoucherImportError(row.rowNumber(), message, row.importGroupNo(), row.sourceLineNo());
    }

    private record ValidatedVoucherImportGroup(VoucherCreateRequest request, VoucherRecord prepared) { }

    private VoucherCreateRequest toImportCreateRequest(String tenantCode, int year, int month, String voucherWord,
        List<ImportVoucherRow> rows) {
        ImportVoucherRow first = rows.get(0);
        List<VoucherEntryRequest> entries = rows.stream()
            .map(row -> new VoucherEntryRequest(
                row.subjectCode(),
                row.entrySummary().isBlank() ? row.summary() : row.entrySummary(),
                row.debitAmount(),
                row.creditAmount(),
                null, null, row.sourceLineNo(), null, null, List.of(row.sourceLineNo()), row.combinations()
            ))
            .toList();
        return new VoucherCreateRequest(
            tenantCode,
            year,
            month,
            null,
            voucherWord,
            first.voucherDate(),
            first.summary(),
            "导入",
            first.sourceNo(),
            null, entries, first.voucherTypeId()
        );
    }

    private ImportVoucherRow parseImportRow(List<String> row, int rowNumber) {
        LocalDate voucherDate = LocalDate.parse(value(row, 2));
        String groupNo = VoucherImportFile.rawCell(row, 0);
        String sourceLineNo = VoucherImportFile.rawCell(row, 1);
        String typeId = value(row, 3);
        String summary = value(row, 4);
        String subjectCode = value(row, 6);
        if (groupNo.isBlank() || sourceLineNo.isBlank() || typeId.isBlank() || summary.isBlank() || subjectCode.isBlank()) {
            throw new BusinessException(2435, "分组编号、来源行编号、凭证类型编码、摘要及科目编码均为必填", HttpStatus.BAD_REQUEST);
        }
        if (row.size() > voucherImportHeaders().size()) throw new BusinessException(2435, "分录包含模板范围外的列", HttpStatus.BAD_REQUEST);
        return new ImportVoucherRow(
            rowNumber, groupNo, sourceLineNo,
            voucherDate.getYear(),
            voucherDate.getMonthValue(),
            voucherDate,
            typeId,
            summary,
            value(row, 5),
            subjectCode,
            value(row, 7),
            importAmount(value(row, 8)),
            importAmount(value(row, 9)),
            parseImportCombinations(value(row, 10))
        );
    }

    private List<VoucherEntryRequest.Combination> parseImportCombinations(String value) {
        if (value.isBlank()) return null;
        try {
            List<VoucherEntryRequest.Combination> groups = AUDIT_JSON.readerForListOf(VoucherEntryRequest.Combination.class)
                .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION).readValue(value);
            if (groups == null || groups.isEmpty() || groups.stream().anyMatch(group -> group == null || group.items() == null
                || group.debit() == null || group.credit() == null || group.debit().isBlank() || group.credit().isBlank())) {
                throw new BusinessException(2436, "辅助组合必须逐组填写借贷金额和完整维度值集合", HttpStatus.BAD_REQUEST);
            }
            for (var group : groups) {
                importAmount(group.debit());
                importAmount(group.credit());
            }
            return groups;
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new BusinessException(2436, "辅助组合须采用模板中的 JSON 数组格式", HttpStatus.BAD_REQUEST);
        }
    }

    private BigDecimal importAmount(String value) {
        if (value.isBlank()) return BigDecimal.ZERO.setScale(2);
        if (!value.matches("[0-9]{1,12}(\\.[0-9]{1,2})?")) {
            throw new BusinessException(2436, "普通凭证导入金额须为非负十进制，整数最多12位，小数最多2位", HttpStatus.BAD_REQUEST);
        }
        return new BigDecimal(value).setScale(2);
    }

    private String formatAuxiliaries(List<VoucherEntryAuxiliaryRecord> auxiliaries) {
        if (auxiliaries == null || auxiliaries.isEmpty()) {
            return "";
        }
        return auxiliaries.stream()
            .map(item -> item.dimName() + "=" + item.valueName())
            .reduce((left, right) -> left + ";" + right)
            .orElse("");
    }

    private List<String> voucherImportHeaders() {
        return List.of("import_group_no", "source_line_no", "凭证日期", "凭证类型编码", "摘要", "来源单号",
            "科目编码", "分录摘要", "借方金额", "贷方金额", "辅助组合(JSON)");
    }

    private boolean isExcel(String format) {
        return "xlsx".equalsIgnoreCase(format) || "excel".equalsIgnoreCase(format);
    }

    private boolean isBlankRow(List<String> row) {
        return row == null || row.stream().allMatch(value -> value == null || value.isBlank());
    }

    private String value(List<String> row, int index) {
        return index >= row.size() || row.get(index) == null ? "" : row.get(index).trim();
    }

    private String csvRows(List<List<String>> rows) {
        StringBuilder content = new StringBuilder();
        for (List<String> row : rows) {
            for (int index = 0; index < row.size(); index++) {
                if (index > 0) {
                    content.append(',');
                }
                content.append(csv(row.get(index)));
            }
            content.append('\n');
        }
        return content.toString();
    }

    private String csv(String value) {
        if (value == null) {
            return "";
        }
        String escaped = value.replace("\"", "\"\"");
        return escaped.contains(",") || escaped.contains("\n") || escaped.contains("\r") || escaped.contains("\"") ? "\"" + escaped + "\"" : escaped;
    }

    private record ImportVoucherRow(
        int rowNumber,
        String importGroupNo,
        String sourceLineNo,
        int year,
        int month,
        LocalDate voucherDate,
        String voucherTypeId,
        String summary,
        String sourceNo,
        String subjectCode,
        String entrySummary,
        BigDecimal debitAmount,
        BigDecimal creditAmount,
        List<VoucherEntryRequest.Combination> combinations
    ) {
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<JsonNode> listTemplates(String tenantCode, int year) {
        return listTemplates(tenantCode, year, null, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<JsonNode> listTemplates(String tenantCode, int year, String templateId, String templateVersionNo) {
        return listTemplates(tenantCode, year, templateId, templateVersionNo, false);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<JsonNode> listTemplates(String tenantCode, int year, String templateId, String templateVersionNo,
        boolean archived) {
        if (!VoucherPeriodInput.isYear(year)) {
            throw new BusinessException(4002, "凭证模板年度须为1至9999的整数", HttpStatus.BAD_REQUEST);
        }
        ensureCurrentTenant(tenantCode);
        if ((templateId == null) != (templateVersionNo == null)) {
            throw new BusinessException(4002, "凭证模板和历史版号须同时提供", HttpStatus.BAD_REQUEST);
        }
        if (archived && templateId != null) {
            throw new BusinessException(4002, "归档模板列表和指定版本须分别查询", HttpStatus.BAD_REQUEST);
        }
        var historicalId = templateId == null ? null : parseEntryTemplateHistoryIdentifier(templateId);
        var historicalVersion = templateVersionNo == null ? null : parseEntryTemplateHistoryIdentifier(templateVersionNo);
        if (tenantTableRouteService == null) {
            if (archived) throw new IllegalStateException("凭证归档模板读取未装配");
            if (historicalId != null) throw entryTemplateVersionNotFound();
            return voucherRepository.findTemplates(tenantCode).stream()
                .filter(template -> template.year() == year)
                .map(VoucherTemplateRecord::toResponse)
                .<JsonNode>map(responseJson::valueToTree)
                .toList();
        }
        try (VoucherBusinessScope scope = tenantTableRouteService.currentVoucherBusiness(
            tenantCode, VoucherBusinessAction.ENTRY_TEMPLATE_READ)) {
            if (voucherFieldPermissions == null || voucherSessions == null) {
                throw new IllegalStateException("凭证模板字段权限来源未装配");
            }
            var facts = voucherFieldPermissions.readCurrentEntryTemplateFieldFacts(scope, voucherSessions);
            var principal = permissionService.currentPrincipal();
            if (principal == null || !tenantCode.equals(principal.homeTenantCode())) {
                throw new IllegalStateException("凭证模板读取主体不一致");
            }
            scope.requireFieldReadSession(voucherSessions, VoucherBusinessAction.ENTRY_TEMPLATE_READ);
            if (historicalId != null) {
                var template = voucherCoreMapper.findEntryTemplateRow(scope, historicalId)
                    .filter(row -> Integer.valueOf(year).equals(row.year))
                    .orElseThrow(VoucherService::entryTemplateVersionNotFound);
                Set<Long> roles = applicableVoucherRoles(facts.grant(), principal, template.creatorUserId);
                if (roles.isEmpty()) throw entryTemplateVersionNotFound();
                var version = entryTemplateVersions.findExactVersion(scope, year, historicalId, historicalVersion)
                    .orElseThrow(VoucherService::entryTemplateVersionNotFound);
                ObjectNode projected = responseJson.createObjectNode();
                projected.put("templateId", historicalId);
                projected.put("tenantCode", tenantCode);
                projected.put("year", year);
                projected.put("createdBy", template.createdBy);
                projected.set("createdAt", responseJson.valueToTree(storedTime(template.createdAt)));
                projected.set("updatedAt", responseJson.valueToTree(version.occurredAt));
                attachEntryTemplateVersion(projected, null, version);
                projectEntryTemplateAmounts(projected, roles, facts.rules());
                scope.requireFieldReadSession(voucherSessions, VoucherBusinessAction.ENTRY_TEMPLATE_READ);
                return List.of(projected);
            }
            var templates = voucherCoreMapper.findEntryTemplateRows(scope, year);
            Map<Long, Set<Long>> visibleTemplateRoles = new LinkedHashMap<>();
            for (var template : templates) {
                Set<Long> roles = applicableVoucherRoles(facts.grant(), principal, template.creatorUserId);
                if (roles.isEmpty()) continue;
                boolean matchesList = archived ? storedFlag(template.archived, "archived")
                    : storedFlag(template.enabled, "enabled") && !storedFlag(template.archived, "archived");
                if (!matchesList) continue;
                if (template.templateId == null || template.templateId <= 0
                    || visibleTemplateRoles.putIfAbsent(template.templateId, roles) != null) {
                    throw new IllegalStateException("凭证模板主档身份不可核");
                }
            }
            Map<Long, VoucherEntryTemplateVersionMapper.VersionRow> versions = new LinkedHashMap<>();
            for (var version : entryTemplateVersions.findLatestVersions(scope, year, List.copyOf(visibleTemplateRoles.keySet()))) {
                if (versions.putIfAbsent(version.templateId, version) != null) {
                    throw new IllegalStateException("凭证模板版本结果重复");
                }
            }
            List<JsonNode> result = new ArrayList<>();
            for (var template : templates) {
                Set<Long> roles = visibleTemplateRoles.get(template.templateId);
                if (roles == null) continue;
                var version = versions.get(template.templateId);
                if (archived) {
                    ObjectNode locator = responseJson.createObjectNode();
                    locator.put("tenantCode", tenantCode);
                    locator.put("year", template.year);
                    locator.put("templateName", template.templateName);
                    locator.putObject("entryTemplateRef").put("templateId", template.templateId.toString())
                        .put("templateVersionNo", version == null ? null : Long.toString(version.versionNo));
                    result.add(locator);
                    continue;
                }
                var response = fixedTableTemplateResponse(scope, template);
                ObjectNode projected = responseJson.valueToTree(response);
                if (version != null) attachEntryTemplateVersion(projected, response, version);
                else projected.putObject("entryTemplateRef").put("templateId", Long.toString(template.templateId))
                    .putNull("templateVersionNo");
                projectEntryTemplateAmounts(projected, roles, facts.rules());
                result.add(projected);
            }
            scope.requireFieldReadSession(voucherSessions, VoucherBusinessAction.ENTRY_TEMPLATE_READ);
            return List.copyOf(result);
        }
    }

    private static long parseEntryTemplateHistoryIdentifier(String value) {
        if (value.matches("[1-9][0-9]{0,18}")) {
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException overflow) {
                throw new BusinessException(4002, "凭证模板或历史版号无效", HttpStatus.BAD_REQUEST);
            }
        }
        throw new BusinessException(4002, "凭证模板或历史版号无效", HttpStatus.BAD_REQUEST);
    }

    private static BusinessException entryTemplateVersionNotFound() {
        return new BusinessException(2432, "凭证模板版本不存在", HttpStatus.NOT_FOUND);
    }

    private static BusinessException entryTemplateApplicationConflict() {
        return new BusinessException(2407, "所选凭证模板已不可用，请重新选择", HttpStatus.CONFLICT);
    }

    private VoucherEntryTemplateSnapshotMapper.Application requireApplicableEntryTemplate(
        VoucherCreateRequest request, String targetSubjectVersion, AccountingBusinessReadScope readScope) {
        JsonNode ref = request.entryTemplateRef();
        if (ref == null) return null;
        if (!ref.isObject() || ref.size() != 2 || !ref.path("templateId").isTextual()
            || !ref.path("templateVersionNo").isTextual()) {
            throw new BusinessException(4002, "凭证模板来源需提供字符串模板标识和版号", HttpStatus.BAD_REQUEST);
        }
        long templateId = parseEntryTemplateHistoryIdentifier(ref.path("templateId").textValue());
        long number = parseEntryTemplateHistoryIdentifier(ref.path("templateVersionNo").textValue());
        permissionService.require("voucher_template:view");
        try (VoucherBusinessScope scope = tenantTableRouteService.currentVoucherBusiness(
                request.tenantCode(), VoucherBusinessAction.ENTRY_TEMPLATE_READ)) {
            var facts = voucherFieldPermissions.readCurrentEntryTemplateFieldFacts(scope, voucherSessions);
            var principal = permissionService.currentPrincipal();
            var template = voucherCoreMapper.findEntryTemplateRow(scope, templateId)
                .filter(row -> Integer.valueOf(request.year()).equals(row.year))
                .orElseThrow(VoucherService::entryTemplateApplicationConflict);
            if (principal == null || !request.tenantCode().equals(principal.homeTenantCode())
                || applicableVoucherRoles(facts.grant(), principal, template.creatorUserId).isEmpty()
                || !storedFlag(template.enabled, "enabled") || storedFlag(template.archived, "archived")
                || !Objects.equals(template.versionCode, targetSubjectVersion)) {
                throw entryTemplateApplicationConflict();
            }
            var source = entryTemplateVersions.findLatestVersion(scope, request.year(), templateId)
                .filter(row -> row.versionNo == number).orElseThrow(VoucherService::entryTemplateApplicationConflict);
            var body = fixedTableTemplateResponse(scope, template);
            ObjectNode projected = responseJson.valueToTree(body);
            attachEntryTemplateVersion(projected, body, source);
            requireCurrentEntryTemplateSelections(readScope, body, projected.required("entries"));
            scope.requireFieldReadSession(voucherSessions, VoucherBusinessAction.ENTRY_TEMPLATE_READ);
            return new VoucherEntryTemplateSnapshotMapper.Application(templateId, number, source.id, template.templateName,
                LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai")), source.afterContent, template.creatorUserId);
        } catch (VoucherEntryTemplateVersionMapper.HistoryConflict unavailable) {
            throw entryTemplateApplicationConflict();
        }
    }

    private void requireCurrentEntryTemplateSelections(AccountingBusinessReadScope readScope,
        VoucherTemplateResponse body, JsonNode definition) {
        try {
            for (int index = 0; index < body.entries().size(); index++) {
                var line = body.entries().get(index);
                var subject = subjectService.findBusinessSubject(readScope, line.subjectCode());
                if (!subject.enabled() || !subject.leaf()) throw entryTemplateApplicationConflict();
                BigDecimal debit = "借".equals(line.direction()) ? line.amount() : BigDecimal.ZERO;
                BigDecimal credit = "贷".equals(line.direction()) ? line.amount() : BigDecimal.ZERO;
                JsonNode groups = definition.get(index).get("combinations");
                if (groups == null) {
                    var selections = line.auxiliaries() == null ? List.<VoucherEntryAuxiliaryRequest>of()
                        : line.auxiliaries().stream().map(value -> new VoucherEntryAuxiliaryRequest(value.dimCode(), value.valueCode())).toList();
                    voucherAuxiliaries.resolveBusinessAuxiliaries(subject, selections, readScope, debit, credit);
                } else {
                    var combinations = AUDIT_JSON.treeToValue(groups, VoucherEntryRequest.Combination[].class);
                    var input = new VoucherEntryRequest(line.subjectCode(), line.summary(), debit, credit,
                        List.of(), null, null, null, null, List.of(), java.util.Arrays.asList(combinations));
                    voucherAuxiliaries.resolveEntryCombinations(input, subject, readScope, debit, credit);
                }
            }
        } catch (JsonProcessingException invalid) {
            throw entryTemplateApplicationConflict();
        } catch (BusinessException rejected) {
            if (rejected.status() == HttpStatus.BAD_REQUEST || rejected.status() == HttpStatus.NOT_FOUND) {
                throw entryTemplateApplicationConflict();
            }
            throw rejected;
        }
    }

    static void projectEntryTemplateAmounts(ObjectNode projected, Set<Long> roles,
        List<RoleFieldPermissionPolicy.FieldRule> rules) {
        String resource = VoucherAuditFieldCatalog.TEMPLATE_LINE;
        FieldAccessLevel access = RoleFieldPermissionPolicy.resolve(resource, roles,
            VoucherAuditFieldCatalog.configurableSensitiveFields(resource), rules).access("amount");
        for (JsonNode line : projected.path("entries")) {
            if (!(line instanceof ObjectNode entry)) throw new IllegalStateException("凭证模板分录结构无效");
            projectEntryTemplateAmount(entry, "amount", access);
            for (JsonNode combination : entry.path("combinations")) {
                if (!(combination instanceof ObjectNode group)) throw new IllegalStateException("凭证模板组合结构无效");
                projectEntryTemplateAmount(group, "debit", access);
                projectEntryTemplateAmount(group, "credit", access);
            }
        }
    }

    private static void projectEntryTemplateAmount(ObjectNode record, String field, FieldAccessLevel access) {
        if (access == FieldAccessLevel.HIDDEN) record.remove(field);
        else if (access == FieldAccessLevel.MASKED && record.hasNonNull(field)) record.put(field, "***");
    }

    private void attachEntryTemplateVersion(ObjectNode projected, VoucherTemplateResponse response,
        VoucherEntryTemplateVersionMapper.VersionRow version) {
        try {
            JsonNode history = AUDIT_JSON.readTree(version.afterContent);
            JsonNode definition = history.path("template");
            if (response != null) {
                ObjectNode base = definition.deepCopy();
                for (JsonNode line : base.required("entries")) {
                    if (!(line instanceof ObjectNode row)) throw new IllegalStateException("凭证模板分录结构无效");
                    row.remove("combinations");
                }
                if (!entryTemplateDefinition(response).equals(base)) {
                    throw new IllegalStateException("凭证模板当前定义与正式版本不一致");
                }
                for (int index = 0; index < response.entries().size(); index++) {
                    JsonNode group = definition.required("entries").get(index).get("combinations");
                    if (group != null) {
                        if (!group.isArray() || group.isEmpty()) throw new IllegalStateException("凭证模板组合结构无效");
                        ((ObjectNode) projected.required("entries").get(index)).set("combinations", group);
                    }
                }
            }
            String number = positiveEntryTemplateIdentifier(history.path("templateVersionNo"));
            projected.put("templateVersionNo", number);
            projected.putObject("entryTemplateRef").put("templateId", Long.toString(version.templateId))
                .put("templateVersionNo", number);
            if (response == null) {
                projected.set("versionCode", definition.required("versionCode"));
                projected.set("templateName", definition.required("templateName"));
                projected.set("entries", definition.required("entries"));
            }
            SourcePreset source = entryTemplateSource(history.path("sourcePreset"));
            if (source != null) projected.set("sourcePreset", responseJson.valueToTree(source));
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("凭证模板正式版本不可解析", failure);
        }
    }

    private static SourcePreset entryTemplateSource(JsonNode source) {
        if (source.isNull()) return null;
        if (!"PLATFORM".equals(source.path("owner").textValue())
            || !"VOUCHER_ENTRY_PRESET".equals(source.path("recordType").textValue())) {
            throw new IllegalStateException("凭证模板正式来源无效");
        }
        return new SourcePreset("PLATFORM", "VOUCHER_ENTRY_PRESET",
            positiveEntryTemplateIdentifier(source.path("templateId")), positiveEntryTemplateIdentifier(source.path("versionNo")));
    }

    private static String positiveEntryTemplateIdentifier(JsonNode value) {
        String text = value.textValue();
        if (text == null || !text.matches("[1-9][0-9]{0,18}")) {
            throw new IllegalStateException("凭证模板正式版本标识无效");
        }
        try {
            Long.parseLong(text);
        } catch (NumberFormatException failure) {
            throw new IllegalStateException("凭证模板正式版本标识无效", failure);
        }
        return text;
    }

    private static ObjectNode entryTemplateDefinition(VoucherTemplateResponse response) {
        ObjectNode definition = AUDIT_JSON.createObjectNode();
        definition.put("templateId", Long.toString(response.templateId()));
        definition.put("year", response.year());
        definition.put("versionCode", response.versionCode());
        definition.put("templateName", response.templateName());
        if (response.entries() == null) {
            definition.putNull("entries");
            return definition;
        }
        ArrayNode entries = definition.putArray("entries");
        for (VoucherTemplateEntryResponse entry : response.entries()) {
            ObjectNode line = AUDIT_JSON.valueToTree(entry);
            if (entry.amount() != null) line.put("amount", entry.amount().toPlainString());
            entries.add(line);
        }
        return definition;
    }

    private static ObjectNode entryTemplateDefinition(VoucherTemplateResponse persisted,
        List<VoucherTemplateEntryRecord> completeEntries) {
        ObjectNode definition = entryTemplateDefinition(persisted);
        for (int index = 0; index < completeEntries.size(); index++) {
            var combinations = completeEntries.get(index).combinations();
            if (combinations != null) ((ObjectNode) definition.required("entries").get(index))
                .set("combinations", AUDIT_JSON.valueToTree(combinations));
        }
        return definition;
    }

    private static ObjectNode comparableEntryTemplate(ObjectNode definition) {
        ObjectNode normalized = definition.deepCopy();
        for (JsonNode line : normalized.path("entries")) {
            if (line instanceof ObjectNode entry) {
                normalizeEntryTemplateAmount(entry, "amount");
                for (JsonNode group : entry.path("combinations")) {
                    if (!(group instanceof ObjectNode allocation)) throw entryTemplateEditConflict();
                    normalizeEntryTemplateAmount(allocation, "debit");
                    normalizeEntryTemplateAmount(allocation, "credit");
                }
            }
        }
        return normalized;
    }

    private static void normalizeEntryTemplateAmount(ObjectNode body, String field) {
        if (!body.hasNonNull(field)) return;
        try {
            body.put(field, new BigDecimal(body.get(field).asText()).stripTrailingZeros().toPlainString());
        } catch (NumberFormatException invalid) {
            throw entryTemplateEditConflict();
        }
    }

    private static boolean sameEntryTemplateAmounts(ObjectNode before, ObjectNode after) {
        JsonNode original = before.path("entries"), proposed = after.path("entries");
        if (!original.isArray() || !proposed.isArray() || original.size() != proposed.size()) return false;
        for (int index = 0; index < original.size(); index++) {
            for (String field : List.of("lineNo", "direction", "amount", "combinations")) {
                if (!original.get(index).path(field).equals(proposed.get(index).path(field))) return false;
            }
        }
        return true;
    }

    private static List<VoucherTemplateEntryResponse> entryTemplateResponseEntries(JsonNode definition) {
        try {
            return List.of(AUDIT_JSON.treeToValue(definition.required("entries"), VoucherTemplateEntryResponse[].class));
        } catch (JsonProcessingException invalid) {
            throw entryTemplateEditConflict();
        }
    }

    private VoucherTemplateRecord persistTemplate(VoucherBusinessScope scope, VoucherTemplateRecord template, Long creatorUserId) {
        VoucherCoreRow.EntryTemplate row = new VoucherCoreRow.EntryTemplate();
        row.year = template.year();
        row.versionCode = template.versionCode();
        row.templateName = template.templateName();
        row.createdBy = template.createdBy();
        row.creatorUserId = creatorUserId;
        row.createdAt = template.createdAt().toString();
        row.updatedAt = template.updatedAt().toString();
        row.entriesIsNull = template.entries() == null ? 1 : 0;
        row.enabled = 1;
        row.archived = 0;
        if (voucherCoreMapper.insertEntryTemplate(scope, row) != 1) {
            throw new IllegalStateException("凭证模板固定表写入数量不符");
        }
        if (row.templateId == null || row.templateId <= 0) throw new IllegalStateException("凭证模板固定表未返回模板ID");
        if (template.entries() == null) {
            return new VoucherTemplateRecord(row.templateId, template.tenantCode(), template.year(),
                template.versionCode(), template.templateName(), null, template.createdBy(), template.createdAt(),
                template.updatedAt());
        }
        writeEntryTemplateLines(scope, row.templateId, template.entries());
        return new VoucherTemplateRecord(row.templateId, template.tenantCode(), template.year(),
            template.versionCode(), template.templateName(), template.entries(), template.createdBy(),
            template.createdAt(), template.updatedAt());
    }

    private void writeEntryTemplateLines(VoucherBusinessScope scope, long templateId, List<VoucherTemplateEntryRecord> entries) {
        for (int index = 0; index < entries.size(); index++) {
            VoucherTemplateEntryRecord entry = entries.get(index);
            VoucherCoreRow.EntryTemplateLine line = new VoucherCoreRow.EntryTemplateLine();
            line.templateId = templateId;
            line.entryOrdinal = index + 1;
            line.lineNo = entry.lineNo();
            line.subjectCode = entry.subjectCode();
            line.subjectName = entry.subjectName();
            line.summary = entry.summary();
            line.direction = entry.direction();
            line.amount = entry.amount();
            line.auxiliariesIsNull = entry.auxiliaries() == null ? 1 : 0;
            if (voucherCoreMapper.insertEntryTemplateLine(scope, line) != 1) {
                throw new IllegalStateException("凭证模板分录固定表写入数量不符");
            }
            if (entry.auxiliaries() == null) continue;
            for (int auxiliaryIndex = 0; auxiliaryIndex < entry.auxiliaries().size(); auxiliaryIndex++) {
                VoucherEntryAuxiliaryRecord auxiliary = entry.auxiliaries().get(auxiliaryIndex);
                VoucherCoreRow.EntryTemplateAuxiliary auxiliaryRow = new VoucherCoreRow.EntryTemplateAuxiliary();
                auxiliaryRow.templateId = templateId;
                auxiliaryRow.entryOrdinal = index + 1;
                auxiliaryRow.auxiliaryOrdinal = auxiliaryIndex + 1;
                auxiliaryRow.dimCode = auxiliary.dimCode();
                auxiliaryRow.dimName = auxiliary.dimName();
                auxiliaryRow.valueCode = auxiliary.valueCode();
                auxiliaryRow.valueName = auxiliary.valueName();
                if (voucherCoreMapper.insertEntryTemplateAuxiliary(scope, auxiliaryRow) != 1) {
                    throw new IllegalStateException("凭证模板辅助项固定表写入数量不符");
                }
            }
        }
    }

    private VoucherTemplateResponse fixedTableTemplateResponse(VoucherBusinessScope scope,
        VoucherCoreRow.EntryTemplate template) {
        List<VoucherCoreRow.EntryTemplateLine> lines = voucherCoreMapper
            .findEntryTemplateLineRows(scope, template.templateId);
        List<VoucherCoreRow.EntryTemplateAuxiliary> auxiliaryRows = voucherCoreMapper
            .findEntryTemplateAuxiliaryRows(scope, template.templateId);
        Map<Integer, List<VoucherEntryAuxiliaryRecord>> auxiliariesByOrdinal = new LinkedHashMap<>();
        for (VoucherCoreRow.EntryTemplateAuxiliary auxiliary : auxiliaryRows) {
            var values = auxiliariesByOrdinal.computeIfAbsent(auxiliary.entryOrdinal, ignored -> new ArrayList<>());
            if (!Integer.valueOf(values.size() + 1).equals(auxiliary.auxiliaryOrdinal)) {
                throw new IllegalStateException("手工模板辅助项顺序不可核");
            }
            values.add(new VoucherEntryAuxiliaryRecord(auxiliary.dimCode, auxiliary.dimName,
                auxiliary.valueCode, auxiliary.valueName));
        }
        boolean entriesAreNull = storedFlag(template.entriesIsNull, "entries_is_null");
        if (entriesAreNull && (!lines.isEmpty() || !auxiliaryRows.isEmpty())) {
            throw new IllegalStateException("手工模板分录NULL标志与子行不一致");
        }
        List<VoucherTemplateEntryResponse> entries = entriesAreNull ? null : new ArrayList<>(lines.size());
        for (var line : lines) {
            if (!Integer.valueOf(entries.size() + 1).equals(line.entryOrdinal)) {
                throw new IllegalStateException("手工模板分录顺序不可核");
            }
            List<VoucherEntryAuxiliaryRecord> lineAuxiliaries = auxiliariesByOrdinal.remove(line.entryOrdinal);
            if (lineAuxiliaries == null) lineAuxiliaries = List.of();
            boolean auxiliariesAreNull = storedFlag(line.auxiliariesIsNull, "auxiliaries_is_null");
            if (auxiliariesAreNull && !lineAuxiliaries.isEmpty()) {
                throw new IllegalStateException("手工模板辅助项NULL标志与子行不一致");
            }
            entries.add(new VoucherTemplateEntryResponse(
                line.lineNo, line.subjectCode, line.subjectName, line.summary, line.direction, line.amount,
                auxiliariesAreNull ? null
                    : lineAuxiliaries.stream().map(VoucherEntryAuxiliaryRecord::toResponse).toList()
            ));
        }
        if (!auxiliariesByOrdinal.isEmpty()) throw new IllegalStateException("手工模板辅助项缺少原分录");
        return new VoucherTemplateResponse(template.templateId, scope.getTenantCode(), template.year,
            template.versionCode, template.templateName, entries, template.createdBy,
            storedTime(template.createdAt), storedTime(template.updatedAt));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherTemplateResponse saveTemplate(VoucherTemplateCreateRequest request) {
        ensureCurrentTenant(request.tenantCode());
        EntryTemplateEdit edit = parseEntryTemplateEdit(request);
        lifecycleWriteGuard.lockForExclusiveEnabledTenant(request.tenantCode());
        if (request.templateName() == null || request.templateName().isBlank()) {
            throw new BusinessException(2430, "模板名称不能为空", HttpStatus.BAD_REQUEST);
        }
        String templateName = request.templateName().trim();
        if (tenantTableRouteService != null) return saveFixedTemplate(request, templateName, edit);
        if (edit != null) throw entryTemplateApplicationConflict();
        String versionCode = request.versionCode() == null || request.versionCode().isBlank()
            ? subjectService.tree(request.tenantCode(), request.year()).versionCode()
            : request.versionCode().trim();
        subjectService.requireEnabledVersionForBusinessWrite(request.tenantCode(), request.year(), versionCode);
        List<VoucherTemplateEntryRecord> entries = buildTemplateEntries(request, versionCode);
        LocalDateTime now = LocalDateTime.now();
        VoucherTemplateRecord candidate = new VoucherTemplateRecord(voucherRepository.nextTemplateId(),
            request.tenantCode(), request.year(), versionCode, templateName, entries, currentOperator(), now, now);
        if (voucherRepository.findTemplates(request.tenantCode()).stream()
            .anyMatch(template -> template.year() == request.year() && template.templateName().equals(templateName))) {
            throw new BusinessException(2431, "模板名称已存在", HttpStatus.BAD_REQUEST);
        }
        VoucherTemplateRecord saved = voucherRepository.saveTemplate(candidate);
        auditService.record(request.tenantCode(), "保存凭证模板", "凭证模板", String.valueOf(saved.templateId()), "", saved.templateName());
        return saved.toResponse();
    }

    private record EntryTemplateEdit(long templateId, long expectedVersion) { }

    private static EntryTemplateEdit parseEntryTemplateEdit(VoucherTemplateCreateRequest request) {
        JsonNode id = request.templateId();
        JsonNode version = request.expectedVersionNo();
        if (id == null && version == null) return null;
        if (id == null || version == null || !id.isTextual() || !version.isTextual()) {
            throw new BusinessException(4002, "模板编辑须成对提交字符串模板标识和当前版号", HttpStatus.BAD_REQUEST);
        }
        return new EntryTemplateEdit(parseEntryTemplateHistoryIdentifier(id.textValue()),
            "0".equals(version.textValue()) ? 0 : parseEntryTemplateHistoryIdentifier(version.textValue()));
    }

    private VoucherTemplateResponse saveFixedTemplate(VoucherTemplateCreateRequest request, String templateName,
        EntryTemplateEdit edit) {
        VoucherYearBinding binding = resolveVoucherYear(request.tenantCode(), request.year(),
            AccountingBusinessAction.ENTRY_TEMPLATE_VALIDATE);
        try (AccountingBusinessReadScope readScope = tenantTableRouteService.currentAccountingBusinessRead(
            binding.route(), binding.action(), binding.year())) {
            String requestedVersion = request.versionCode() == null ? "" : request.versionCode().trim();
            if (!requestedVersion.isBlank() && !Objects.equals(requestedVersion, binding.year().getVersionCode())) {
                throw new BusinessException(2425, "新模板必须使用当前年度科目版本", HttpStatus.BAD_REQUEST);
            }
            String versionCode = binding.year().getVersionCode();
            List<VoucherTemplateEntryRecord> entries = buildTemplateEntries(request, versionCode, readScope);
            LocalDateTime now = LocalDateTime.now();
            VoucherTemplateRecord candidate = new VoucherTemplateRecord(edit == null ? 0 : edit.templateId(),
                request.tenantCode(), request.year(),
                versionCode, templateName, entries, currentOperator(), now, now);
            return withVoucherWriteScope(request.tenantCode(), VoucherBusinessAction.ENTRY_TEMPLATE_MANAGE, scope -> {
                if (edit != null) return editFixedTemplate(scope, candidate, edit);
                if (voucherCoreMapper.findEntryTemplateRows(scope, request.year()).stream()
                    .anyMatch(template -> templateName.equals(template.templateName))) {
                    throw new BusinessException(2431, "模板名称已存在", HttpStatus.BAD_REQUEST);
                }
                var pending = beginVoucherAudit(scope);
                Long creator = pending.creatorUserId();
                requireEditableFields(scope, creator, Map.of(
                    VoucherAuditFieldCatalog.TEMPLATE, Set.of("year", "versionCode", "templateName"),
                    VoucherAuditFieldCatalog.TEMPLATE_LINE, Set.of("lineNo", "subjectCode", "subjectName",
                        "summary", "direction", "amount", "auxiliaries")));
                VoucherTemplateRecord saved = persistTemplate(scope, candidate, creator);
                VoucherCoreRow.EntryTemplate actual = voucherCoreMapper.findEntryTemplateRow(scope, saved.templateId())
                    .orElseThrow(() -> new IllegalStateException("凭证模板写入后不存在"));
                var persisted = fixedTableTemplateResponse(scope, actual);
                var writtenEntries = persisted.entries();
                if (!Objects.equals(actual.templateId, saved.templateId()) || !Objects.equals(actual.year, saved.year())
                    || !Objects.equals(actual.versionCode, saved.versionCode())
                    || !Objects.equals(actual.templateName, saved.templateName())
                    || !Objects.equals(actual.createdBy, saved.createdBy())
                    || !Objects.equals(actual.creatorUserId, pending.creatorUserId())
                    || !Objects.equals(actual.createdAt, saved.createdAt().toString())
                    || !Objects.equals(actual.updatedAt, saved.updatedAt().toString())
                    || !Integer.valueOf(0).equals(actual.entriesIsNull)
                    || !Integer.valueOf(1).equals(actual.enabled) || !Integer.valueOf(0).equals(actual.archived)
                    || !sameTemplateEntries(saved.toResponse().entries(), writtenEntries)) {
                    throw new IllegalStateException("凭证模板写入后事实与目标不一致");
                }
                ObjectNode version = AUDIT_JSON.createObjectNode();
                version.put("templateVersionNo", INITIAL_ENTRY_TEMPLATE_VERSION);
                version.putNull("sourcePreset");
                ObjectNode definition = entryTemplateDefinition(persisted, saved.entries());
                version.set("template", definition);
                var completeEntries = entryTemplateResponseEntries(definition);
                scope.requireSourceSession(voucherSessions);
                entryTemplateVersions.appendInitial(scope, actual.templateId, version.toString(),
                    creator, actual.createdBy, actual.createdAt);
                ObjectNode beforeSnapshot = templateAuditSnapshot(null, null);
                ObjectNode afterSnapshot = templateAuditSnapshot(actual, completeEntries);
                retainChangedAuditFields(beforeSnapshot, afterSnapshot);
                long actualTemplateId = actual.templateId;
                pending.prepare(new VoucherAuditIntent(scope, VoucherAuditOperation.TEMPLATE_CREATE, actualTemplateId,
                    actualTemplateId, beforeSnapshot.toString(), afterSnapshot.toString(),
                    new AuditEventIdentity(ENTRY_TEMPLATE_CREATED_SOURCE, Long.toString(actualTemplateId), null)));
                return new VoucherTemplateResponse(persisted.templateId(), persisted.tenantCode(), persisted.year(),
                    persisted.versionCode(), persisted.templateName(), completeEntries, persisted.createdBy(),
                    persisted.createdAt(), persisted.updatedAt(), INITIAL_ENTRY_TEMPLATE_VERSION, null);
            });
        }
    }

    private VoucherTemplateResponse editFixedTemplate(VoucherBusinessScope scope, VoucherTemplateRecord candidate,
        EntryTemplateEdit edit) {
        long templateId = edit.templateId();
        if (!voucherCoreMapper.lockEntryTemplate(scope, templateId)) throw entryTemplateVersionNotFound();
        var header = voucherCoreMapper.findEntryTemplateRow(scope, templateId)
            .filter(row -> Integer.valueOf(candidate.year()).equals(row.year) && !storedFlag(row.archived, "archived"))
            .orElseThrow(VoucherService::entryTemplateVersionNotFound);
        scope.requireTargetOwner(new VoucherOwnerProof(null, scope, VoucherBusinessAction.ENTRY_TEMPLATE_MANAGE,
            templateId, header.creatorUserId, true));
        scope.requireEntryTemplateEdit(templateId);
        scope.requireSourceSession(voucherSessions);

        try {
            var previous = entryTemplateVersions.lockLatestVersionForUpdate(scope, candidate.year(), templateId).orElse(null);
            long actualVersion = previous == null ? 0 : previous.versionNo;
            if (actualVersion != edit.expectedVersion()) throw entryTemplateEditConflict();

            var original = fixedTableTemplateResponse(scope, header);
            JsonNode source = AUDIT_JSON.nullNode();
            ObjectNode before = entryTemplateDefinition(original);
            if (previous != null) {
                attachEntryTemplateVersion(responseJson.valueToTree(original), original, previous);
                JsonNode previousBody = AUDIT_JSON.readTree(previous.afterContent);
                before = (ObjectNode) previousBody.required("template");
                source = previousBody.required("sourcePreset");
            }
            SourcePreset sourcePreset = entryTemplateSource(source);
            var proposed = candidate.toResponse();
            var oldComparable = comparableEntryTemplate(before);
            var newComparable = comparableEntryTemplate(entryTemplateDefinition(proposed));
            Set<String> unchangedAmounts = sameEntryTemplateAmounts(oldComparable, newComparable) ? Set.of("amount") : Set.of();
            requireEditableFields(scope, header.creatorUserId,
                Map.of(VoucherAuditFieldCatalog.TEMPLATE_LINE, Set.of("amount")), unchangedAmounts);
            if (actualVersion > 0 && oldComparable.equals(newComparable)) {
                return entryTemplateResult(original, entryTemplateResponseEntries(before), actualVersion, sourcePreset);
            }
            if (actualVersion == Long.MAX_VALUE) throw entryTemplateEditConflict();
            if (voucherCoreMapper.findEntryTemplateRows(scope, candidate.year()).stream()
                .anyMatch(row -> row.templateId != templateId && candidate.templateName().equals(row.templateName))) {
                throw new BusinessException(2431, "模板名称已存在", HttpStatus.BAD_REQUEST);
            }

            ObjectNode beforeAudit = templateAuditSnapshot(header,
                previous == null ? original.entries() : entryTemplateResponseEntries(before));
            var pending = beginVoucherAudit(scope);
            header.templateName = candidate.templateName();
            header.versionCode = candidate.versionCode();
            header.entriesIsNull = 0;
            header.updatedAt = candidate.updatedAt().toString();
            voucherCoreMapper.reviseEntryTemplate(scope, header);
            List<VoucherTemplateEntryResponse> originalEntries = original.entries() == null ? List.of() : original.entries();
            int auxiliaryCount = originalEntries.stream().mapToInt(line -> line.auxiliaries() == null ? 0 : line.auxiliaries().size()).sum();
            voucherCoreMapper.removeEntryTemplateDefinition(scope, templateId, originalEntries.size(), auxiliaryCount);
            writeEntryTemplateLines(scope, templateId, candidate.entries());

            var writtenHeader = requirePersistedTemplate(scope, header);
            var written = fixedTableTemplateResponse(scope, writtenHeader);
            if (!sameTemplateEntries(proposed.entries(), written.entries())) {
                throw new IllegalStateException("手工凭证模板编辑后的分录与本次提交不一致");
            }
            long nextVersion = actualVersion + 1;
            ObjectNode version = AUDIT_JSON.createObjectNode().put("templateVersionNo", Long.toString(nextVersion));
            version.set("sourcePreset", source);
            ObjectNode definition = entryTemplateDefinition(written, candidate.entries());
            version.set("template", definition);
            var completeEntries = entryTemplateResponseEntries(definition);
            long historyId = entryTemplateVersions.appendUpdate(scope, candidate.year(), templateId, actualVersion,
                version.toString(), pending.creatorUserId(), candidate.createdBy(), writtenHeader.updatedAt);
            ObjectNode afterAudit = templateAuditSnapshot(writtenHeader, completeEntries);
            retainChangedAuditFields(beforeAudit, afterAudit);
            pending.prepare(new VoucherAuditIntent(scope, VoucherAuditOperation.TEMPLATE_EDIT, templateId, templateId,
                beforeAudit.toString(), afterAudit.toString(), new AuditEventIdentity(ENTRY_TEMPLATE_EDITED_SOURCE,
                    Long.toString(templateId), Long.toString(historyId))));
            return entryTemplateResult(written, completeEntries, nextVersion, sourcePreset);
        } catch (VoucherEntryTemplateVersionMapper.HistoryConflict | JsonProcessingException conflict) {
            throw entryTemplateEditConflict();
        }
    }

    private static BusinessException entryTemplateEditConflict() {
        return new BusinessException(2407, "凭证模板版本已变化或无法核实，请重新读取后编辑", HttpStatus.CONFLICT);
    }

    private static VoucherTemplateResponse entryTemplateResult(VoucherTemplateResponse actual,
        List<VoucherTemplateEntryResponse> entries, long version, SourcePreset source) {
        return new VoucherTemplateResponse(actual.templateId(), actual.tenantCode(), actual.year(), actual.versionCode(),
            actual.templateName(), entries, actual.createdBy(), actual.createdAt(), actual.updatedAt(), Long.toString(version), source);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteTemplate(long templateId, String tenantCode) {
        ensureCurrentTenant(tenantCode);
        lifecycleWriteGuard.lockForExclusiveEnabledTenant(tenantCode);
        String templateName;
        if (tenantTableRouteService == null) {
            VoucherTemplateRecord template = voucherRepository.findTemplate(templateId)
                .orElseThrow(() -> new BusinessException(2432, "凭证模板不存在", HttpStatus.NOT_FOUND));
            if (!template.tenantCode().equals(tenantCode)) {
                throw new BusinessException(2433, "凭证模板不属于当前企业", HttpStatus.FORBIDDEN);
            }
            voucherRepository.deleteTemplate(templateId);
            templateName = template.templateName();
        } else {
            templateName = withVoucherWriteScope(tenantCode, VoucherBusinessAction.ENTRY_TEMPLATE_ARCHIVE, scope -> {
                scope.requireSourceSession(voucherSessions);
                if (!voucherCoreMapper.lockEntryTemplate(scope, templateId)) {
                    throw new BusinessException(2432, "凭证模板不存在", HttpStatus.NOT_FOUND);
                }
                VoucherCoreRow.EntryTemplate template = voucherCoreMapper.findEntryTemplateRow(scope, templateId)
                    .orElseThrow(() -> new BusinessException(2432, "凭证模板不存在", HttpStatus.NOT_FOUND));
                if (storedFlag(template.archived, "archived")) {
                    throw new BusinessException(2432, "凭证模板不存在", HttpStatus.NOT_FOUND);
                }
                scope.requireTargetOwner(new VoucherOwnerProof(null, scope, VoucherBusinessAction.ENTRY_TEMPLATE_ARCHIVE,
                    template.templateId, template.creatorUserId, true));
                var entriesBefore = fixedTableTemplateResponse(scope, template).entries();
                ObjectNode before = templateAuditSnapshot(template, entriesBefore);
                var pending = beginVoucherAudit(scope);
                Set<String> changed = new java.util.LinkedHashSet<>();
                if (storedFlag(template.enabled, "enabled")) changed.add("enabled");
                changed.add("archived");
                requireEditableFields(scope, scope.targetCreatorUserId(),
                    Map.of(VoucherAuditFieldCatalog.TEMPLATE, changed));
                template.enabled = 0;
                template.archived = 1;
                template.updatedAt = LocalDateTime.now().toString();
                if (voucherCoreMapper.updateEntryTemplate(scope, template) != 1) {
                    throw new IllegalStateException("凭证模板固定表更新数量不符");
                }
                VoucherCoreRow.EntryTemplate actual = requirePersistedTemplate(scope, template);
                var entriesAfter = fixedTableTemplateResponse(scope, actual).entries();
                if (!sameTemplateEntries(entriesBefore, entriesAfter)) {
                    throw new IllegalStateException("凭证模板删除后分录事实不一致");
                }
                ObjectNode after = templateAuditSnapshot(actual, entriesAfter);
                retainChangedAuditFields(before, after);
                long actualTemplateId = actual.templateId;
                pending.prepare(new VoucherAuditIntent(scope, VoucherAuditOperation.TEMPLATE_DELETE, actualTemplateId,
                    actualTemplateId, before.toString(), after.toString(),
                    new AuditEventIdentity(ENTRY_TEMPLATE_ARCHIVED_SOURCE, Long.toString(actualTemplateId), null)));
                return template.templateName;
            });
        }
        if (tenantTableRouteService == null) auditService.record(tenantCode, "删除凭证模板", "凭证模板", String.valueOf(templateId), templateName, "");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<VoucherSummaryResponse> listSummaries(String tenantCode, String keyword, boolean includeDisabled) {
        var principal = permissionService.currentPrincipal();
        if (principal.isCrossTenant() || "system".equalsIgnoreCase(principal.homeTenantCode())
            || !Objects.equals(tenantCode, principal.tenantCode()) || !Objects.equals(tenantCode, principal.homeTenantCode())) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
        String normalizedKeyword = keyword == null ? "" : keyword.trim();
        if (tenantTableRouteService == null) {
            permissionService.require(!includeDisabled && principal.permissions().contains("voucher:edit")
                ? "voucher:edit" : "voucher:create");
            return voucherRepository.findSummaries(tenantCode, normalizedKeyword, includeDisabled).stream()
                .filter(summary -> includeDisabled || validLibrarySummary(summary.summaryText()))
                .map(VoucherSummaryRecord::toResponse)
                .toList();
        }
        VoucherBusinessAction action = VoucherBusinessAction.SUMMARY_READ;
        if (includeDisabled) {
            permissionService.require("voucher:create");
        } else {
            var actor = permissionService.currentHomeFacts(tenantCode);
            if (actor == null || !tenantCode.equals(actor.homeTenantCode()) || !Long.valueOf(principal.userId()).equals(actor.userId())) {
                throw new TenantLifecycleFenceException("摘要候选查询的当前操作者不可核");
            }
            if (actor.forAction("voucher:create").isEmpty()) {
                if (actor.forAction("voucher:edit").isEmpty()) {
                    permissionService.denyCurrentHomeAction(tenantCode, "voucher:edit");
                }
                action = VoucherBusinessAction.SUMMARY_EDIT_CANDIDATE_READ;
            }
        }
        try (VoucherBusinessScope scope = tenantTableRouteService.currentVoucherBusiness(tenantCode, action)) {
            return voucherCoreMapper.findSummaryRows(scope, normalizedKeyword, includeDisabled).stream()
                .filter(summary -> includeDisabled || validLibrarySummary(summary.summaryText))
                .map(summary -> new VoucherSummaryRecord(summary.summaryId, tenantCode, summary.category,
                    summary.summaryText, Objects.requireNonNull(summary.usageCount, "usage_count缺失"),
                    storedFlag(summary.enabled, "enabled"), storedTime(summary.updatedAt)).toResponse())
                .toList();
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherSummaryResponse saveSummary(VoucherSummarySaveRequest request) {
        ensureCurrentTenant(request.tenantCode());
        lifecycleWriteGuard.lockForExclusiveEnabledTenant(request.tenantCode());
        String summaryText = normalizedSummary(request.summaryText());
        String category = normalizedCategory(request.category());
        if (tenantTableRouteService != null) {
            return withVoucherWriteScope(request.tenantCode(), VoucherBusinessAction.VOUCHER_CREATE, scope -> {
                VoucherSummaryRecord existing = voucherCoreMapper.findSummaryRowByText(scope, summaryText)
                    .map(row -> fixedSummary(scope.getTenantCode(), row)).orElse(null);
                if (existing != null) return existingSummaryForCreate(existing, summaryText, category).toResponse();
                var candidate = new VoucherSummaryRecord(0, request.tenantCode(), category,
                    summaryText, 0, true, LocalDateTime.now());
                return insertAuditedSummary(scope, candidate).toResponse();
            });
        }
        var existing = voucherRepository.findSummaryByText(request.tenantCode(), summaryText);
        if (existing.isPresent()) return existingSummaryForCreate(existing.get(), summaryText, category).toResponse();
        var saved = new VoucherSummaryRecord(voucherRepository.nextSummaryId(), request.tenantCode(), category,
            summaryText, 0, true, LocalDateTime.now());
        return voucherRepository.saveSummary(saved).toResponse();
    }

    private static VoucherSummaryRecord existingSummaryForCreate(VoucherSummaryRecord existing, String requestedText,
        String requestedCategory) {
        if (!existing.enabled() || !Objects.equals(existing.summaryText(), requestedText)
            || !Objects.equals(existing.category(), requestedCategory)) {
            throw new BusinessException(4002, "摘要已存在，请使用编辑或启用操作", HttpStatus.BAD_REQUEST);
        }
        return existing;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherSummaryResponse updateSummary(long summaryId, VoucherSummarySaveRequest request) {
        ensureCurrentTenant(request.tenantCode());
        lifecycleWriteGuard.lockForExclusiveEnabledTenant(request.tenantCode());
        if (tenantTableRouteService != null) {
            return withVoucherWriteScope(request.tenantCode(), VoucherBusinessAction.VOUCHER_EDIT, scope -> {
                VoucherSummaryRecord current = voucherCoreMapper.findSummaryRow(scope, summaryId)
                    .map(row -> fixedSummary(scope.getTenantCode(), row))
                    .orElseThrow(() -> new BusinessException(2434, "常用摘要不存在", HttpStatus.NOT_FOUND));
                String summaryText = normalizedSummary(request.summaryText());
                if (!Objects.equals(current.summaryText(), summaryText)
                    && voucherCoreMapper.hasOtherSummaryWithText(scope, summaryId, summaryText)) {
                    throw duplicateSummaryForUpdate();
                }
                VoucherSummaryRecord updated = current.withContent(normalizedCategory(request.category()), summaryText);
                return updateAuditedSummary(scope, current, updated).toResponse();
            });
        }
        VoucherSummaryRecord current = voucherRepository.findSummary(summaryId)
            .orElseThrow(() -> new BusinessException(2434, "常用摘要不存在", HttpStatus.NOT_FOUND));
        if (!current.tenantCode().equals(request.tenantCode())) {
            throw new BusinessException(2435, "常用摘要不属于当前企业", HttpStatus.FORBIDDEN);
        }
        String summaryText = normalizedSummary(request.summaryText());
        if (!Objects.equals(current.summaryText(), summaryText)
            && voucherRepository.findSummaryByText(current.tenantCode(), summaryText).isPresent()) {
            throw duplicateSummaryForUpdate();
        }
        return voucherRepository.saveSummary(current.withContent(normalizedCategory(request.category()), summaryText)).toResponse();
    }

    private static BusinessException duplicateSummaryForUpdate() {
        return new BusinessException(4002, "该摘要内容已存在，请使用其他内容或维护原有摘要", HttpStatus.BAD_REQUEST);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<VoucherResponse> batchReview(VoucherBatchRequest request) {
        lockBatchTenant(request, VoucherBusinessAction.VOUCHER_REVIEW);
        return request.voucherIds().stream().map(this::review).toList();
    }

    public List<VoucherResponse> batchPost(VoucherBatchRequest request) {
        java.util.function.Supplier<List<VoucherResponse>> postAll = () -> {
            lockBatchTenant(request, VoucherBusinessAction.VOUCHER_POST);
            return request.voucherIds().stream().map(this::post).toList();
        };
        if (voucherItemTransaction == null) return postAll.get();
        if (voucherTransactions == null || TransactionSynchronizationManager.isActualTransactionActive()) {
            return voucherItemTransaction.execute(status -> postAll.get());
        }
        return voucherTransactions.execute(voucherItemTransaction, status -> postAll.get());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<VoucherResponse> batchVoid(VoucherBatchRequest request) {
        lockBatchTenant(request, VoucherBusinessAction.VOUCHER_VOID);
        return request.voucherIds().stream().map(this::voidVoucher).toList();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<VoucherResponse> batchRestore(VoucherBatchRequest request) {
        lockBatchTenant(request, VoucherBusinessAction.VOUCHER_RESTORE);
        return request.voucherIds().stream().map(this::restoreVoucher).toList();
    }

    public List<VoucherBatchItemResult> batchPostResults(VoucherBatchRequest request) {
        return runVoucherBatch(request, this::post, true);
    }

    public List<VoucherBatchItemResult> batchSubmitResults(VoucherBatchRequest request) {
        return runVoucherBatch(request, this::submit, true);
    }

    public List<VoucherBatchItemResult> batchReviewResults(VoucherBatchRequest request) {
        return runVoucherBatch(request, id -> {
            var versions = request.expectedVersions();
            if (versions == null) return review(id);
            var version = versions.get(id.toString());
            if (version == null || !version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() < 0) {
                throw new BusinessException(2407, "凭证提交版本无效，请刷新后再复核", HttpStatus.BAD_REQUEST);
            }
            return review(id, version.intValue());
        }, true);
    }

    public List<VoucherBatchItemResult> batchVoidResults(VoucherBatchRequest request) {
        return runVoucherBatch(request, this::voidVoucher);
    }

    public List<VoucherBatchItemResult> batchRestoreResults(VoucherBatchRequest request) {
        return runVoucherBatch(request, this::restoreVoucher);
    }

    private List<VoucherBatchItemResult> runVoucherBatch(VoucherBatchRequest request, Function<Long, VoucherResponse> action) {
        return runVoucherBatch(request, action, false);
    }

    private List<VoucherBatchItemResult> runVoucherBatch(VoucherBatchRequest request, Function<Long, VoucherResponse> action,
        boolean actionOwnsTransaction) {
        List<Long> ids = request == null ? null : request.voucherIds();
        if (ids == null || ids.isEmpty() || ids.stream().anyMatch(id -> id == null || id <= 0)
            || new HashSet<>(ids).size() != ids.size()) {
            throw new IllegalArgumentException("凭证编号须为不重复的正整数");
        }
        if (voucherItemTransaction == null || TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("凭证批量操作要求每张凭证使用独立事务");
        }
        var results = new ArrayList<VoucherBatchItemResult>(ids.size());
        boolean unknown = false;
        for (Long voucherId : ids) {
            String id = voucherId.toString();
            if (unknown) {
                results.add(new VoucherBatchItemResult(id, VoucherBatchItemResult.Outcome.NOT_ATTEMPTED, null,
                    "前一张凭证结果待确认，本张未执行"));
                continue;
            }
            VoucherBatchItemResult result;
            var rollbackConfirmed = new AtomicBoolean();
            try {
                if (actionOwnsTransaction) {
                    try {
                        VoucherResponse saved = action.apply(voucherId);
                        result = new VoucherBatchItemResult(id, VoucherBatchItemResult.Outcome.SUCCESS, null, null,
                            saved.status(), saved.formalNo());
                    } catch (BusinessException rejected) {
                        result = new VoucherBatchItemResult(id, VoucherBatchItemResult.Outcome.FAILED, rejected.code(), rejected.getMessage());
                    }
                } else {
                    result = voucherItemTransaction.execute(status -> {
                        try {
                            VoucherResponse saved = action.apply(voucherId);
                            if (status.isRollbackOnly()) {
                                return new VoucherBatchItemResult(id, VoucherBatchItemResult.Outcome.FAILED, 9001, "本张凭证操作已回滚");
                            }
                            return new VoucherBatchItemResult(id, VoucherBatchItemResult.Outcome.SUCCESS, null, null,
                                saved.status(), saved.formalNo());
                        } catch (BusinessException rejected) {
                            status.setRollbackOnly();
                            return new VoucherBatchItemResult(id, VoucherBatchItemResult.Outcome.FAILED, rejected.code(), rejected.getMessage());
                        } catch (RuntimeException failure) {
                            if (status.isNewTransaction() && TransactionSynchronizationManager.isSynchronizationActive()) {
                                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                                    @Override
                                    public void afterCompletion(int completion) {
                                        rollbackConfirmed.set(completion == STATUS_ROLLED_BACK);
                                    }
                                });
                            }
                            throw failure;
                        }
                    });
                }
            } catch (RuntimeException unresolved) {
                LOG.warn("Voucher batch item failed, voucherId={}, rollbackConfirmed={}, exceptionType={}",
                    id, rollbackConfirmed.get(), unresolved.getClass().getSimpleName());
                if (rollbackConfirmed.get()) {
                    result = new VoucherBatchItemResult(id, VoucherBatchItemResult.Outcome.FAILED, 9001, "本张凭证操作已回滚");
                } else {
                    result = new VoucherBatchItemResult(id, VoucherBatchItemResult.Outcome.UNKNOWN, null,
                        "操作结果待确认，请刷新凭证状态后再处理");
                    unknown = true;
                }
            }
            if (results.isEmpty() && Integer.valueOf(2006).equals(result.errorCode())) {
                throw new BusinessException(2006, result.message(), HttpStatus.FORBIDDEN);
            }
            results.add(result);
        }
        return List.copyOf(results);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<VoucherTypeResponse> listTypes(String tenantCode) {
        ensureCurrentTenant(tenantCode);
        if (tenantTableRouteService == null) {
            return voucherRepository.findTypes(tenantCode).stream().map(VoucherTypeRecord::toResponse).toList();
        }
        try (VoucherBusinessScope scope = tenantTableRouteService.currentVoucherBusiness(
            tenantCode, VoucherBusinessAction.VOUCHER_VIEW)) {
            return voucherCoreMapper.findTypeRows(scope).stream()
                .map(type -> storedType(tenantCode, type).toResponse())
                .toList();
        }
    }

    private static boolean storedFlag(Integer value, String field) {
        if (value == null || (value != 0 && value != 1)) {
            throw new IllegalStateException("凭证固定表布尔字段无效: " + field);
        }
        return value == 1;
    }

    private static LocalDateTime storedTime(String value) {
        return value == null ? null : LocalDateTime.parse(value);
    }

    private VoucherSummaryRecord fixedSummary(String tenantCode, VoucherCoreRow.Summary row) {
        return new VoucherSummaryRecord(
            Objects.requireNonNull(row.summaryId, "summary_id缺失"), tenantCode,
            row.category,
            Objects.requireNonNull(row.summaryText, "summary_text缺失"),
            Objects.requireNonNull(row.usageCount, "usage_count缺失"),
            storedFlag(row.enabled, "enabled"), storedTime(row.updatedAt));
    }

    private static VoucherCoreRow.Summary summaryRow(VoucherSummaryRecord record) {
        VoucherCoreRow.Summary row = new VoucherCoreRow.Summary();
        row.summaryId = record.summaryId();
        row.category = record.category();
        row.summaryText = record.summaryText();
        row.usageCount = record.usageCount();
        row.enabled = record.enabled() ? 1 : 0;
        row.updatedAt = record.updatedAt() == null ? null : record.updatedAt().toString();
        return row;
    }

    private VoucherSummaryRecord insertSummary(VoucherBusinessScope scope, VoucherSummaryRecord record) {
        VoucherCoreRow.Summary row = summaryRow(record);
        row.summaryId = null;
        if (voucherCoreMapper.insertSummary(scope, row) != 1) {
            throw new IllegalStateException("常用摘要固定表写入数量不符");
        }
        if (row.summaryId == null || row.summaryId <= 0) {
            throw new IllegalStateException("常用摘要生成的ID不可核");
        }
        return fixedSummary(scope.getTenantCode(), row);
    }

    private VoucherSummaryRecord insertAuditedSummary(VoucherBusinessScope scope, VoucherSummaryRecord candidate) {
        requireVoucherConfigurationAudit(scope);
        var completion = new TransactionSynchronization() {
            private boolean suspended;
            private boolean appended;
            @Override public void suspend() { suspended = true; }
            @Override public void beforeCommit(boolean readOnly) {
                if (readOnly || suspended || !appended) {
                    throw new IllegalStateException("新增常用摘要的成功审计未完成");
                }
            }
        };
        TransactionSynchronizationManager.registerSynchronization(completion);
        VoucherSummaryRecord written = requirePersistedSummary(scope, insertSummary(scope, candidate));
        beginVoucherConfigurationAudit(scope, SummaryCreatedAuditProof.ACTION_TYPE, SummaryCreatedAuditProof.TARGET_TYPE,
            Long.toString(written.summaryId())).appendVoucherSummaryCreated(new SummaryCreatedAuditProof(scope, written));
        completion.appended = true;
        return written;
    }

    private VoucherSummaryRecord updateAuditedSummary(VoucherBusinessScope scope, VoucherSummaryRecord before,
        VoucherSummaryRecord expected) {
        boolean textChanged = !before.summaryText().equals(expected.summaryText());
        boolean contentChanged = textChanged || !Objects.equals(before.category(), expected.category());
        if (!contentChanged && before.enabled() == expected.enabled()) return before;
        String action = contentChanged ? "修改常用摘要" : expected.enabled() ? "启用常用摘要" : "停用常用摘要";
        var audit = beginVoucherConfigurationAudit(scope, action, "常用摘要", Long.toString(before.summaryId()));
        if (voucherCoreMapper.updateSummary(scope, summaryRow(expected)) != 1) {
            throw new IllegalStateException("常用摘要固定表更新数量不符");
        }
        VoucherSummaryRecord written = requirePersistedSummary(scope, expected);
        scope.checkCurrentAction();
        audit.appendSuccess(summaryAuditFacts(before).toString(),
            summaryAuditFacts(written).put("summaryTextChanged", textChanged).toString());
        return written;
    }

    private VoucherSummaryRecord requirePersistedSummary(VoucherBusinessScope scope, VoucherSummaryRecord expected) {
        VoucherSummaryRecord actual = voucherCoreMapper.findSummaryRow(scope, expected.summaryId())
            .map(row -> fixedSummary(scope.getTenantCode(), row))
            .orElseThrow(() -> new IllegalStateException("常用摘要写入后不存在"));
        if (actual.summaryId() <= 0 || !expected.equals(actual)) {
            throw new IllegalStateException("常用摘要写入后事实与目标不一致");
        }
        return actual;
    }

    private static ObjectNode summaryAuditFacts(VoucherSummaryRecord summary) {
        return AUDIT_JSON.createObjectNode()
            .put("summaryId", Long.toString(summary.summaryId()))
            .put("category", summary.category())
            .put("usageCount", summary.usageCount())
            .put("enabled", summary.enabled());
    }

    /** 仅由常用摘要实际新增并读回后的路径签发。 */
    public static final class SummaryCreatedAuditProof {
        private static final String ACTION_TYPE = "新增常用摘要";
        private static final String TARGET_TYPE = "常用摘要";

        private final Thread owner = Thread.currentThread();
        private final VoucherBusinessScope sourceScope;
        private final String afterSnapshot;
        private final AuditEventIdentity sourceIdentity;
        private boolean claimed;

        private SummaryCreatedAuditProof(VoucherBusinessScope sourceScope, VoucherSummaryRecord written) {
            this.sourceScope = sourceScope;
            this.afterSnapshot = summaryAuditFacts(written).toString();
            this.sourceIdentity = new AuditEventIdentity("voucher.summary-created.v1", Long.toString(written.summaryId()), null);
        }

        public VoucherBusinessScope sourceScope() { return sourceScope; }
        public String afterSnapshot() { return afterSnapshot; }

        public boolean matches(String actionType, String targetType, String targetCode) {
            return ACTION_TYPE.equals(actionType) && TARGET_TYPE.equals(targetType)
                && sourceIdentity.eventKey().equals(targetCode);
        }

        public AuditEventIdentity claimAuditSource() {
            if (Thread.currentThread() != owner || claimed) {
                throw new IllegalStateException("常用摘要新增审计来源不可重复或跨线程使用");
            }
            claimed = true;
            return sourceIdentity;
        }
    }

    private static VoucherTypeRecord fixedType(String tenantCode, VoucherCoreRow.Type row) {
        return new VoucherTypeRecord(tenantCode, Objects.requireNonNull(row.typeCode, "type_code缺失"),
            Objects.requireNonNull(row.typeName, "type_name缺失"), Objects.requireNonNull(row.voucherWord, "voucher_word缺失"),
            Objects.requireNonNull(row.numberPrefix, "number_prefix缺失"), Objects.requireNonNull(row.numberRule, "number_rule缺失"),
            storedFlag(row.defaultType, "default_type"), storedFlag(row.enabled, "enabled"),
            storedFlag(row.systemPreset, "system_preset"));
    }

    private static VoucherTypeRecord storedType(String tenantCode, VoucherCoreRow.Type row) {
        return new VoucherTypeRecord(tenantCode, row.typeCode, row.typeName, row.voucherWord,
            row.numberPrefix, row.numberRule, storedFlag(row.defaultType, "default_type"),
            storedFlag(row.enabled, "enabled"), storedFlag(row.systemPreset, "system_preset"));
    }

    private static VoucherCoreRow.Type typeRow(VoucherTypeRecord record) {
        VoucherCoreRow.Type row = new VoucherCoreRow.Type();
        row.typeCode = record.typeCode();
        row.typeName = record.typeName();
        row.voucherWord = record.voucherWord();
        row.numberPrefix = record.numberPrefix();
        row.numberRule = record.numberRule();
        row.defaultType = record.defaultType() ? 1 : 0;
        row.enabled = record.enabled() ? 1 : 0;
        row.systemPreset = record.systemPreset() ? 1 : 0;
        return row;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherTypeResponse saveType(VoucherTypeRequest request) {
        ensureCurrentTenant(request.tenantCode());
        lifecycleWriteGuard.lockForExclusiveEnabledTenant(request.tenantCode());
        String typeCode = request.typeCode().trim();
        validateNumberRule(request.numberRule());
        if (tenantTableRouteService != null) {
            return withVoucherWriteScope(request.tenantCode(), VoucherBusinessAction.VOUCHER_CREATE, scope -> {
                if (voucherCoreMapper.findTypeRow(scope, typeCode).isPresent()) {
                    throw new BusinessException(2442, "凭证类型编码已存在", HttpStatus.BAD_REQUEST);
                }
                if (request.defaultType() && voucherCoreMapper.findTypeRows(scope).stream()
                    .anyMatch(type -> storedFlag(type.defaultType, "default_type"))) {
                    throw new BusinessException(2446, "当前凭证创建权限不能调整已有默认凭证类型", HttpStatus.FORBIDDEN);
                }
                VoucherTypeRecord created = new VoucherTypeRecord(
                    request.tenantCode(), typeCode, request.typeName().trim(), request.voucherWord().trim(),
                    request.numberPrefix().trim(), "MONTHLY", request.defaultType(), request.enabled(), false);
                var audit = beginVoucherConfigurationAudit(scope, "新增凭证类型", "凭证类型", typeCode);
                if (voucherCoreMapper.insertType(scope, typeRow(created)) != 1) {
                    throw new IllegalStateException("凭证类型固定表写入数量不符");
                }
                VoucherTypeRecord actual = requirePersistedType(scope, created);
                scope.checkCurrentAction();
                audit.appendSuccess("{}", typeAuditSnapshot(actual));
                return actual.toResponse();
            });
        }
        if (voucherRepository.findType(request.tenantCode(), typeCode).isPresent()) {
            throw new BusinessException(2442, "凭证类型编码已存在", HttpStatus.BAD_REQUEST);
        }
        clearDefaultType(request.tenantCode(), request.defaultType());
        return voucherRepository.saveType(new VoucherTypeRecord(
            request.tenantCode(), typeCode, request.typeName().trim(), request.voucherWord().trim(),
            request.numberPrefix().trim(), request.numberRule(), request.defaultType(), request.enabled(), false
        )).toResponse();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherTypeResponse updateType(String typeCode, VoucherTypeRequest request) {
        ensureCurrentTenant(request.tenantCode());
        lifecycleWriteGuard.lockForExclusiveEnabledTenant(request.tenantCode());
        if (!typeCode.equals(request.typeCode().trim())) {
            throw new BusinessException(2443, "凭证类型编码不允许修改", HttpStatus.BAD_REQUEST);
        }
        validateNumberRule(request.numberRule());
        if (tenantTableRouteService != null) {
            return withVoucherWriteScope(request.tenantCode(), VoucherBusinessAction.VOUCHER_EDIT, scope -> {
                VoucherTypeRecord current = voucherCoreMapper.findTypeRow(scope, typeCode)
                    .map(row -> fixedType(request.tenantCode(), row))
                    .orElseThrow(() -> new BusinessException(2444, "凭证类型不存在", HttpStatus.NOT_FOUND));
                VoucherTypeRecord updated = new VoucherTypeRecord(
                    current.tenantCode(), current.typeCode(), request.typeName().trim(), request.voucherWord().trim(),
                    request.numberPrefix().trim(), current.numberRule(), request.defaultType(), request.enabled(),
                    current.systemPreset());
                updateAuditedTypes(scope, current, updated);
                return updated.toResponse();
            });
        }
        VoucherTypeRecord current = voucherRepository.findType(request.tenantCode(), typeCode)
            .orElseThrow(() -> new BusinessException(2444, "凭证类型不存在", HttpStatus.NOT_FOUND));
        clearDefaultType(request.tenantCode(), request.defaultType());
        return voucherRepository.saveType(new VoucherTypeRecord(
            current.tenantCode(), current.typeCode(), request.typeName().trim(), request.voucherWord().trim(),
            request.numberPrefix().trim(), request.numberRule(), request.defaultType(), request.enabled(), current.systemPreset()
        )).toResponse();
    }

    private void clearDefaultType(String tenantCode, boolean requestedDefault) {
        if (!requestedDefault) {
            return;
        }
        voucherRepository.findTypes(tenantCode).stream()
            .filter(VoucherTypeRecord::defaultType)
            .forEach(record -> voucherRepository.saveType(record.withDefaultType(false)));
    }

    private void updateAuditedTypes(VoucherBusinessScope scope, VoucherTypeRecord current, VoucherTypeRecord requested) {
        var changes = new ArrayList<VoucherTypeChange>();
        if (requested.defaultType()) {
            for (var row : voucherCoreMapper.findTypeRows(scope)) {
                if (requested.typeCode().equals(row.typeCode) || !storedFlag(row.defaultType, "default_type")) continue;
                VoucherTypeRecord previousDefault = storedType(scope.getTenantCode(), row);
                changes.add(prepareTypeChange(scope, previousDefault, previousDefault.withDefaultType(false)));
            }
        }
        if (!current.equals(requested)) changes.add(prepareTypeChange(scope, current, requested));
        for (var change : changes) {
            if (voucherCoreMapper.updateType(scope, typeRow(change.after())) != 1) {
                throw new IllegalStateException("凭证类型固定表更新数量不符");
            }
        }
        List<VoucherTypeRecord> written = changes.stream().map(change -> requirePersistedType(scope, change.after())).toList();
        scope.checkCurrentAction();
        for (int i = 0; i < changes.size(); i++) {
            var change = changes.get(i);
            change.audit().appendSuccess(typeAuditSnapshot(change.before()), typeAuditSnapshot(written.get(i)));
        }
    }

    private VoucherTypeChange prepareTypeChange(VoucherBusinessScope scope, VoucherTypeRecord before, VoucherTypeRecord after) {
        return new VoucherTypeChange(before, after,
            beginVoucherConfigurationAudit(scope, "修改凭证类型", "凭证类型", after.typeCode()));
    }

    private VoucherTypeRecord requirePersistedType(VoucherBusinessScope scope, VoucherTypeRecord expected) {
        VoucherTypeRecord actual = voucherCoreMapper.findTypeRow(scope, expected.typeCode())
            .map(row -> storedType(scope.getTenantCode(), row))
            .orElseThrow(() -> new IllegalStateException("凭证类型写入后不存在"));
        if (!actual.equals(expected)) throw new IllegalStateException("凭证类型写入后事实与目标不一致");
        return actual;
    }

    private static String typeAuditSnapshot(VoucherTypeRecord type) {
        return AUDIT_JSON.createObjectNode()
            .put("typeCode", type.typeCode())
            .put("typeName", type.typeName())
            .put("voucherWord", type.voucherWord())
            .put("numberPrefix", type.numberPrefix())
            .put("numberRule", type.numberRule())
            .put("defaultType", type.defaultType())
            .put("enabled", type.enabled())
            .put("systemPreset", type.systemPreset())
            .toString();
    }

    private record VoucherTypeChange(VoucherTypeRecord before, VoucherTypeRecord after,
        TenantBusinessAuditWriter.Context audit) { }

    private void validateNumberRule(String numberRule) {
        if (!List.of("MONTHLY", "YEARLY", "CONTINUOUS").contains(numberRule)) {
            throw new BusinessException(2445, "编号规则不正确", HttpStatus.BAD_REQUEST);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherSummaryResponse updateSummaryStatus(long summaryId, VoucherSummaryStatusRequest request) {
        ensureCurrentTenant(request.tenantCode());
        lifecycleWriteGuard.lockForExclusiveEnabledTenant(request.tenantCode());
        if (tenantTableRouteService != null) {
            return withVoucherWriteScope(request.tenantCode(), VoucherBusinessAction.VOUCHER_DELETE, scope -> {
                VoucherSummaryRecord current = voucherCoreMapper.findSummaryRow(scope, summaryId)
                    .map(row -> fixedSummary(scope.getTenantCode(), row))
                    .orElseThrow(() -> new BusinessException(2434, "常用摘要不存在", HttpStatus.NOT_FOUND));
                VoucherSummaryRecord updated = current.withEnabled(request.enabled());
                return updateAuditedSummary(scope, current, updated).toResponse();
            });
        }
        VoucherSummaryRecord current = voucherRepository.findSummary(summaryId)
            .orElseThrow(() -> new BusinessException(2434, "常用摘要不存在", HttpStatus.NOT_FOUND));
        if (!current.tenantCode().equals(request.tenantCode())) {
            throw new BusinessException(2435, "常用摘要不属于当前企业", HttpStatus.FORBIDDEN);
        }
        return voucherRepository.saveSummary(current.withEnabled(request.enabled())).toResponse();
    }

    private List<VoucherTemplateEntryRecord> buildTemplateEntries(VoucherTemplateCreateRequest request, String versionCode) {
        return buildTemplateEntries(request, versionCode, null);
    }

    private List<VoucherTemplateEntryRecord> buildTemplateEntries(VoucherTemplateCreateRequest request,
        String versionCode, AccountingBusinessReadScope readScope) {
        if (request.entries() == null || request.entries().isEmpty()) {
            throw new BusinessException(2436, "凭证模板至少需要一条分录", HttpStatus.BAD_REQUEST);
        }
        List<VoucherTemplateEntryRecord> entries = new ArrayList<>();
        for (int index = 0; index < request.entries().size(); index++) {
            VoucherTemplateEntryRequest entry = request.entries().get(index);
            if (entry.subjectCode() == null || entry.subjectCode().isBlank()) {
                throw new BusinessException(2437, "模板分录必须选择科目", HttpStatus.BAD_REQUEST);
            }
            AccountingSubjectResponse subject = readScope == null
                ? subjectService.find(request.tenantCode(), request.year(), versionCode, entry.subjectCode())
                : subjectService.findBusinessSubject(readScope, entry.subjectCode());
            if (!subject.enabled()) {
                throw new BusinessException(2438, "停用科目不能保存到凭证模板：" + subject.subjectCode(), HttpStatus.BAD_REQUEST);
            }
            if (!subject.leaf()) {
                throw new BusinessException(2439, "凭证模板只能选择末级科目：" + subject.subjectCode(), HttpStatus.BAD_REQUEST);
            }
            String direction = normalizeDirection(entry.direction());
            if (entry.amount() != null && (entry.amount().signum() < 0 || entry.amount().stripTrailingZeros().scale() > 2)) {
                throw new BusinessException(2440, "模板金额须非负且最多两位小数", HttpStatus.BAD_REQUEST);
            }
            BigDecimal amount = money(entry.amount());
            BigDecimal debit = "借".equals(direction) ? amount : BigDecimal.ZERO;
            BigDecimal credit = "贷".equals(direction) ? amount : BigDecimal.ZERO;
            List<VoucherEntryAuxiliaryRecord> auxiliaries;
            List<VoucherEntryRequest.Combination> combinations = null;
            if (entry.combinations() != null) {
                var input = new VoucherEntryRequest(subject.subjectCode(), entry.summary(), debit, credit,
                    entry.auxiliaries(), null, null, null, null, List.of(), entry.combinations());
                voucherAuxiliaries.resolveEntryCombinations(input, subject, readScope, debit, credit);
                auxiliaries = List.of();
                combinations = entry.combinations().stream().map(group -> new VoucherEntryRequest.Combination(
                    group.debit(), group.credit(), List.copyOf(group.items()))).toList();
            } else {
                auxiliaries = readScope == null
                    ? resolveAuxiliaries(request.tenantCode(), versionCode, subject.subjectCode(), entry.auxiliaries(), false)
                    : voucherAuxiliaries.resolveBusinessAuxiliaries(subject, entry.auxiliaries(), readScope, debit, credit);
            }
            entries.add(new VoucherTemplateEntryRecord(
                index + 1,
                subject.subjectCode(),
                subject.subjectName(),
                entry.summary() == null ? "" : entry.summary().trim(),
                direction,
                amount,
                auxiliaries,
                combinations
            ));
        }
        return entries;
    }

    private String normalizeDirection(String direction) {
        if ("贷".equals(direction) || "credit".equalsIgnoreCase(direction)) {
            return "贷";
        }
        return "借";
    }

    private void recordSummaries(String tenantCode, String voucherSummary, List<VoucherEntryRequest> entries) {
        useSummary(tenantCode, voucherSummary);
        if (entries == null) {
            return;
        }
        for (VoucherEntryRequest entry : entries) {
            if (entry != null) {
                useSummary(tenantCode, entry.summary());
            }
        }
    }

    private void recordSummaries(VoucherBusinessScope scope, String tenantCode, String voucherSummary,
        List<VoucherEntryRequest> entries, boolean allowInsert) {
        useSummary(scope, tenantCode, voucherSummary, allowInsert);
        if (entries == null) return;
        for (VoucherEntryRequest entry : entries) {
            if (entry != null) useSummary(scope, tenantCode, entry.summary(), allowInsert);
        }
    }

    private void recordSummaries(ExternalVoucherWriteScope scope, String tenantCode, String voucherSummary,
        List<VoucherEntryRequest> entries) {
        useSummary(scope, tenantCode, voucherSummary);
        if (entries == null) return;
        for (VoucherEntryRequest entry : entries) {
            if (entry != null) useSummary(scope, tenantCode, entry.summary());
        }
    }

    private void useSummary(String tenantCode, String summaryText) {
        if (summaryText == null || summaryText.isBlank()) {
            return;
        }
        String normalized = summaryText.trim();
        if (!validLibrarySummary(normalized)) return;
        var existing = voucherRepository.findSummaryByText(tenantCode, summaryText);
        if (existing.isEmpty() && !summaryText.equals(normalized)) {
            existing = voucherRepository.findSummaryByText(tenantCode, normalized);
        }
        if (existing.isPresent() && !existing.get().enabled()) return;
        VoucherSummaryRecord record = existing
            .map(VoucherSummaryRecord::used)
            .orElseGet(() -> new VoucherSummaryRecord(
                voucherRepository.nextSummaryId(),
                tenantCode,
                "自动收录",
                normalized,
                1,
                true,
                LocalDateTime.now()
            ));
        voucherRepository.saveSummary(record);
    }

    private void useSummary(VoucherBusinessScope scope, String tenantCode, String summaryText,
        boolean allowInsert) {
        if (summaryText == null || summaryText.isBlank()) return;
        String normalized = summaryText.trim();
        if (!validLibrarySummary(normalized)) return;
        var match = voucherCoreMapper.findSummaryRowByText(scope, summaryText);
        if (match.isEmpty() && !summaryText.equals(normalized)) {
            match = voucherCoreMapper.findSummaryRowByText(scope, normalized);
        }
        VoucherSummaryRecord existing = match.map(row -> fixedSummary(scope.getTenantCode(), row)).orElse(null);
        if (existing == null) {
            if (!allowInsert) return;
            var created = new VoucherSummaryRecord(0, tenantCode, "自动收录", normalized, 1, true, LocalDateTime.now());
            if (voucherCoreMapper.insertSummary(scope, summaryRow(created)) != 1) {
                throw new IllegalStateException("常用摘要固定表写入数量不符");
            }
        } else if (existing.enabled() && voucherCoreMapper.countSummaryUse(scope, existing.summaryId(),
            existing.summaryText(), LocalDateTime.now().toString()) != 1) {
            throw new IllegalStateException("常用摘要使用记录与原启用摘要不一致");
        }
    }

    private void useSummary(ExternalVoucherWriteScope scope, String tenantCode, String summaryText) {
        if (summaryText == null || summaryText.isBlank()) return;
        String normalized = summaryText.trim();
        if (!validLibrarySummary(normalized)) return;
        var match = voucherCoreMapper.findSummaryRowByText(scope, summaryText);
        if (match.isEmpty() && !summaryText.equals(normalized)) {
            match = voucherCoreMapper.findSummaryRowByText(scope, normalized);
        }
        VoucherSummaryRecord existing = match.map(row -> fixedSummary(scope.getTenantCode(), row)).orElse(null);
        if (existing == null) {
            var created = new VoucherSummaryRecord(0, tenantCode, "自动收录", normalized, 1, true, LocalDateTime.now());
            if (voucherCoreMapper.insertSummary(scope, summaryRow(created)) != 1) {
                throw new IllegalStateException("常用摘要固定表写入数量不符");
            }
        } else if (existing.enabled() && voucherCoreMapper.countSummaryUse(scope, existing.summaryId(),
            existing.summaryText(), LocalDateTime.now().toString()) != 1) {
            throw new IllegalStateException("常用摘要使用记录与原启用摘要不一致");
        }
    }

    private String normalizedSummary(String summaryText) {
        String text = summaryText == null ? "" : summaryText.trim();
        if (!validLibrarySummary(text)) {
            throw new BusinessException(2441, "摘要须为1至200个字符的有效文本", HttpStatus.BAD_REQUEST);
        }
        return text;
    }

    private static boolean validLibrarySummary(String text) {
        return text != null && !text.isBlank() && text.codePointCount(0, text.length()) <= 200
            && java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(text);
    }

    private String normalizedCategory(String category) {
        return category == null || category.isBlank() ? null : category.trim();
    }

    private VoucherRecord voucher(long voucherId) {
        if (tenantTableRouteService != null) {
            JwtUserPrincipal principal = permissionService.currentPrincipal();
            if (principal != null && principal.isCrossTenant()) {
                throw new IllegalStateException("跨企凭证访问须经原授权和同事务审计入口");
            }
            String tenantCode = principal == null ? null : principal.tenantCode();
            ensureCurrentTenant(tenantCode);
            try (VoucherBusinessScope scope = tenantTableRouteService.currentVoucherBusiness(
                tenantCode, VoucherBusinessAction.VOUCHER_VIEW)) {
                VoucherCoreRow.Voucher row = voucherCoreMapper.findVoucherRow(scope, voucherId)
                    .orElseThrow(() -> new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND));
                return fixedTableRecord(scope, row);
            }
        }
        VoucherRecord record = voucherRepository.find(voucherId)
            .orElseThrow(() -> new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND));
        ensureCurrentTenant(record.tenantCode());
        return record;
    }

    private VoucherRecord fixedTableRecord(VoucherBusinessScope scope, VoucherCoreRow.Voucher voucher) {
        List<VoucherCoreRow.Entry> entries = voucherCoreMapper.findEntryRows(scope, voucher.voucherId);
        List<Long> entryIds = entries.stream().map(entry -> entry.entryId).toList();
        return fixedTableRecord(scope.getTenantCode(), voucher, entries,
            voucherCoreMapper.findEntryAuxiliaryRows(scope, entryIds),
            voucherCoreMapper.findEntrySourceLineRows(scope, entryIds), voucherCoreMapper.findEntryCombinationRows(scope, entryIds));
    }

    private VoucherRecord fixedTableRecord(ExternalVoucherWriteScope scope, VoucherCoreRow.Voucher voucher) {
        List<VoucherCoreRow.Entry> entries = voucherCoreMapper.findEntryRows(scope, voucher.voucherId);
        List<Long> entryIds = entries.stream().map(entry -> entry.entryId).toList();
        return fixedTableRecord(scope.getTenantCode(), voucher, entries,
            voucherCoreMapper.findEntryAuxiliaryRows(scope, entryIds),
            voucherCoreMapper.findEntrySourceLineRows(scope, entryIds), voucherCoreMapper.findEntryCombinationRows(scope, entryIds));
    }

    private VoucherRecord fixedTableRecord(CrossTenantVoucherReadScope scope, VoucherCoreRow.Voucher voucher) {
        List<VoucherCoreRow.Entry> entries = voucherCoreMapper.findCrossTenantEntryRows(scope, List.of(voucher.voucherId));
        List<Long> entryIds = entries.stream().map(entry -> entry.entryId).toList();
        return fixedTableRecord(scope.getTenantCode(), voucher, entries,
            voucherCoreMapper.findCrossTenantEntryAuxiliaryRows(scope, entryIds),
            voucherCoreMapper.findCrossTenantEntrySourceLineRows(scope, entryIds));
    }

    private VoucherRecord fixedTableRecord(String tenantCode, VoucherCoreRow.Voucher voucher,
        List<VoucherCoreRow.Entry> entries, List<VoucherCoreRow.EntryAuxiliary> auxiliaryRows,
        List<VoucherCoreRow.EntrySourceLine> sourceLineRows) {
        return fixedTableRecord(tenantCode, voucher, entries, auxiliaryRows, sourceLineRows, List.of());
    }

    private VoucherRecord fixedTableRecord(String tenantCode, VoucherCoreRow.Voucher voucher,
        List<VoucherCoreRow.Entry> entries, List<VoucherCoreRow.EntryAuxiliary> auxiliaryRows,
        List<VoucherCoreRow.EntrySourceLine> sourceLineRows, List<VoucherCoreRow.EntryCombination> combinationRows) {
        if (voucher.voucherId == null || voucher.voucherId <= 0 || voucher.year == null || voucher.month == null
            || voucher.versionCode == null || voucher.status == null || voucher.submissionVersion == null
            || entries == null || auxiliaryRows == null || sourceLineRows == null) {
            throw new IllegalStateException("凭证固定表主档事实无法核实");
        }
        boolean entriesAreNull = storedFlag(voucher.entriesIsNull, "entries_is_null");
        if (entriesAreNull && !entries.isEmpty()) throw new IllegalStateException("凭证分录NULL标志与子行不一致");
        Set<Long> entryIds = new HashSet<>();
        Map<Long, List<VoucherCoreRow.EntryCombination>> combinationsByEntry = new LinkedHashMap<>();
        for (var combination : combinationRows) {
            combinationsByEntry.computeIfAbsent(combination.entryId, ignored -> new ArrayList<>()).add(combination);
        }
        Map<Long, List<VoucherCoreRow.EntryAuxiliary>> auxiliariesByEntry = new LinkedHashMap<>();
        for (VoucherCoreRow.EntryAuxiliary auxiliary : auxiliaryRows) {
            if (auxiliary.entryId == null || auxiliary.auxiliaryOrdinal == null || auxiliary.auxiliaryOrdinal < 1) {
                throw new IllegalStateException("凭证辅助项身份无法核实");
            }
            auxiliariesByEntry.computeIfAbsent(auxiliary.entryId, ignored -> new ArrayList<>()).add(auxiliary);
        }
        Map<Long, List<VoucherCoreRow.EntrySourceLine>> sourceLinesByEntry = new LinkedHashMap<>();
        for (VoucherCoreRow.EntrySourceLine sourceLine : sourceLineRows) {
            if (sourceLine.entryId == null || sourceLine.sourceOrdinal == null || sourceLine.sourceOrdinal < 1) {
                throw new IllegalStateException("凭证来源行身份无法核实");
            }
            sourceLinesByEntry.computeIfAbsent(sourceLine.entryId, ignored -> new ArrayList<>()).add(sourceLine);
        }
        List<VoucherEntryRecord> records = entriesAreNull ? null : new ArrayList<>();
        int expectedOrdinal = 1;
        for (VoucherCoreRow.Entry entry : entries) {
            if (entry.entryId == null || entry.voucherId == null || entry.voucherId.longValue() != voucher.voucherId
                || entry.entryOrdinal == null || entry.entryOrdinal != expectedOrdinal++ || entry.lineNo == null
                || !entryIds.add(entry.entryId)) {
                throw new IllegalStateException("凭证分录身份或顺序无法核实");
            }
            List<VoucherCoreRow.EntryAuxiliary> auxiliaryFacts = auxiliariesByEntry.remove(entry.entryId);
            List<VoucherCoreRow.EntrySourceLine> sourceFacts = sourceLinesByEntry.remove(entry.entryId);
            if (auxiliaryFacts == null) auxiliaryFacts = List.of();
            if (sourceFacts == null) sourceFacts = List.of();
            boolean auxiliariesAreNull = storedFlag(entry.auxiliariesIsNull, "auxiliaries_is_null");
            boolean sourceLinesAreNull = storedFlag(entry.sourceLineNosIsNull, "source_line_nos_is_null");
            if ((auxiliariesAreNull && !auxiliaryFacts.isEmpty()) || (sourceLinesAreNull && !sourceFacts.isEmpty())) {
                throw new IllegalStateException("凭证分录子数组NULL标志与子行不一致");
            }
            requireSequentialAuxiliaryRows(auxiliaryFacts);
            requireSequentialSourceLineRows(sourceFacts);
            List<VoucherEntryAuxiliaryRecord> auxiliaries = auxiliariesAreNull ? null : auxiliaryFacts.stream()
                .map(row -> new VoucherEntryAuxiliaryRecord(row.dimCode, row.dimName, row.valueCode, row.valueName)).toList();
            List<String> sourceLineNos = sourceLinesAreNull ? null : sourceFacts.stream()
                .map(row -> row.sourceLineNo).toList();
            var combinations = readEntryCombinations(entry, combinationsByEntry.remove(entry.entryId));
            if (combinations != null && !auxiliariesAreNull) {
                throw new IllegalStateException("凭证分录同时持有旧辅助明细及正式组合");
            }
            records.add(new VoucherEntryRecord(entry.entryId, entry.voucherId, entry.lineNo, entry.subjectCode,
                entry.subjectName, entry.summary, entry.debitAmount, entry.creditAmount, auxiliaries,
                entry.cashFlowItemKey, entry.sourceLineNo, entry.sourceAggregationKey,
                entry.sourceRuleEntrySequence, sourceLineNos, combinations));
        }
        if (!auxiliariesByEntry.isEmpty() || !sourceLinesByEntry.isEmpty() || !combinationsByEntry.isEmpty()) {
            throw new IllegalStateException("凭证孤立辅助项或来源行无法核实");
        }
        return new VoucherRecord(voucher.voucherId, tenantCode, voucher.year, voucher.month, voucher.versionCode,
            voucher.voucherType, voucher.internalNo, voucher.formalNo, voucher.voucherDate, voucher.summary,
            voucher.source, voucher.sourceNo, voucher.sourceVersion, voucher.status, voucher.createdBy,
            voucher.reviewedBy, voucher.postedBy, storedTime(voucher.createdAt), storedTime(voucher.reviewedAt),
            storedTime(voucher.postedAt), records, voucher.submissionVersion,
            voucher.everPosted == null ? null : storedFlag(voucher.everPosted, "ever_posted"), voucher.businessNo,
            voucher.voucherTypeId, voucher.sequenceNo, voucher.requireAttachmentCount());
    }

    static List<VoucherEntryCombination> readEntryCombinations(VoucherCoreRow.Entry entry,
        List<VoucherCoreRow.EntryCombination> rows) {
        if (rows == null) return null;
        var result = new ArrayList<VoucherEntryCombination>();
        var byId = new LinkedHashMap<Long, List<VoucherCoreRow.EntryCombination>>();
        for (var row : rows) {
            if (row.combinationId == null || row.combinationId <= 0) throw new IllegalStateException("凭证辅助组合缺少稳定ID");
            byId.computeIfAbsent(row.combinationId, ignored -> new ArrayList<>()).add(row);
        }
        BigDecimal debit = BigDecimal.ZERO;
        BigDecimal credit = BigDecimal.ZERO;
        Set<String> combinationKeys = new HashSet<>();
        for (var group : byId.values()) {
            var head = group.getFirst();
            if (!Integer.valueOf(result.size() + 1).equals(head.combinationOrdinal)
                || head.debit == null || head.credit == null || head.combinationKey == null) {
                throw new IllegalStateException("凭证辅助组合的金额或原顺序无法核实");
            }
            // 每组分配沿用原借贷侧和符号。只对总和会把普通借100拆成120和负20，扭曲按辅助值筛选的发生额。
            if (!sameAllocationDirection(head.debit, entry.debitAmount) || !sameAllocationDirection(head.credit, entry.creditAmount)) {
                throw new IllegalStateException("凭证组合借贷方向或符号与分录原额不符");
            }
            var items = new ArrayList<VoucherEntryCombination.Item>();
            for (var item : group) {
                if (item.dimTypeId == null) {
                    if (group.size() != 1 || item.valueId != null) throw new IllegalStateException("凭证空组合来源无法核实");
                    continue;
                }
                if (item.valueId == null || item.valueId <= 0 || item.dimCode == null || item.dimName == null
                    || item.valueCode == null || item.valueName == null) {
                    throw new IllegalStateException("凭证组合值来源无法核实");
                }
                items.add(new VoucherEntryCombination.Item(item.dimTypeId, item.valueId.toString(), item.dimCode,
                    item.dimName, item.valueCode, item.valueName));
            }
            items.sort(java.util.Comparator.comparing(VoucherEntryCombination.Item::dimTypeId));
            var combination = new VoucherEntryCombination(head.debit, head.credit, items);
            if (!head.combinationKey.equals(combination.key())) throw new IllegalStateException("凭证组合原身份与摘要不符");
            if (!combinationKeys.add(head.combinationKey)) throw new IllegalStateException("凭证分录有重复辅助组合");
            result.add(combination);
            debit = debit.add(head.debit);
            credit = credit.add(head.credit);
        }
        if (!sameAmount(debit, entry.debitAmount) || !sameAmount(credit, entry.creditAmount)) {
            throw new IllegalStateException("凭证组合借贷合计与分录原额不符");
        }
        return List.copyOf(result);
    }

    private static boolean sameAllocationDirection(BigDecimal allocation, BigDecimal entryAmount) {
        return entryAmount != null && (allocation.signum() == 0 || allocation.signum() == entryAmount.signum());
    }

    private static void requireExplicitCombinationEdit(VoucherRecord current, VoucherCreateRequest request) {
        if (current.entries() != null && current.entries().stream().anyMatch(entry -> entry.combinations() != null)
            && (request.entries() == null || request.entries().stream().anyMatch(entry -> entry == null || entry.combinations() == null))) {
            throw new BusinessException(2418, "编辑有辅助组合的凭证须提交完整组合", HttpStatus.BAD_REQUEST);
        }
    }

    private static void requireLegacyReversalAllocationSupport(VoucherRecord voucher) {
        if (voucher.entries() != null && voucher.entries().stream().anyMatch(entry -> entry.combinations() != null)) {
            throw new BusinessException(2423, "当前红冲入口尚无法保全原辅助组合分配", HttpStatus.CONFLICT);
        }
    }

    private void requireSequentialAuxiliaryRows(List<VoucherCoreRow.EntryAuxiliary> rows) {
        for (int index = 0; index < rows.size(); index++) {
            if (rows.get(index).auxiliaryOrdinal != index + 1) throw new IllegalStateException("凭证辅助项顺序无法核实");
        }
    }

    private void requireSequentialSourceLineRows(List<VoucherCoreRow.EntrySourceLine> rows) {
        for (int index = 0; index < rows.size(); index++) {
            if (rows.get(index).sourceOrdinal != index + 1) throw new IllegalStateException("凭证来源行顺序无法核实");
        }
    }

    private <T> T withVoucherWriteScope(String tenantCode, VoucherBusinessAction action,
        Function<VoucherBusinessScope, T> operation) {
        if (tenantTableRouteService == null) return operation.apply(null);
        BusinessWriteRoute route = tenantTableRouteService.currentExclusiveWrite();
        if (!Objects.equals(tenantCode, route.getTenantCode())) {
            throw new BusinessException(2402, "凭证不属于当前企业", HttpStatus.FORBIDDEN);
        }
        try (VoucherBusinessScope scope = tenantTableRouteService.currentVoucherBusiness(route, action)) {
            return operation.apply(scope);
        }
    }

    private <T> T withVoucherWriteScope(VoucherWriteContext writeContext, VoucherBusinessAction action,
        Function<VoucherBusinessScope, T> operation) {
        if (tenantTableRouteService == null) return operation.apply(null);
        BusinessWriteRoute route = writeContext.route();
        if (route == null || !Objects.equals(writeContext.voucher().tenantCode(), route.getTenantCode())) {
            throw new BusinessException(2402, "凭证不属于当前企业", HttpStatus.FORBIDDEN);
        }
        try (VoucherBusinessScope scope = tenantTableRouteService.currentVoucherBusiness(route, action)) {
            scope.requireTargetOwner(writeContext.ownerProof());
            return operation.apply(scope);
        }
    }

    private void ensureVoucherMutationAllowed(VoucherBusinessScope scope, String tenantCode, int year, int month,
        String actionName) {
        if (scope == null) periodService.ensureAccountingMutationAllowed(tenantCode, year, month, actionName);
        else periodService.ensureAccountingMutationAllowed(scope, year, month, actionName);
    }

    private <T> T withVoucherReadScope(String tenantCode, VoucherBusinessAction action,
        Function<VoucherBusinessScope, T> operation) {
        if (tenantTableRouteService == null) return operation.apply(null);
        try (VoucherBusinessScope scope = tenantTableRouteService.currentVoucherBusiness(tenantCode, action)) {
            return operation.apply(scope);
        }
    }

    private boolean isPostedVoucher(VoucherBusinessScope scope, long voucherId) {
        if (scope == null) {
            return voucherRepository.find(voucherId).map(item -> "已记账".equals(item.status())).orElse(false);
        }
        return voucherCoreMapper.findVoucherRow(scope, voucherId)
            .map(row -> "已记账".equals(row.status)).orElse(false);
    }

    private VoucherRecord persistVoucher(Object scope, VoucherRecord record,
        boolean insert, boolean replaceEntries) {
        return persistVoucher(scope, record, insert, replaceEntries, null);
    }

    private VoucherRecord persistVoucher(Object scope, VoucherRecord record,
        boolean insert, boolean replaceEntries, Long creatorUserId) {
        return persistVoucher(scope, record, insert, replaceEntries, creatorUserId, false);
    }

    private VoucherRecord persistVoucher(Object scope, VoucherRecord record,
        boolean insert, boolean replaceEntries, Long creatorUserId, boolean externalRedReversal) {
        return persistVoucher(scope, record, insert, replaceEntries, creatorUserId, externalRedReversal, null, null);
    }

    private VoucherRecord persistVoucher(Object scope, VoucherRecord record,
        boolean insert, boolean replaceEntries, Long creatorUserId, boolean externalRedReversal,
        VoucherController.ManualDraftCreation manualCreation,
        Long expectedDraftRevision) {
        if (externalRedReversal && (!(scope instanceof ExternalVoucherWriteScope) || !insert || !replaceEntries)) {
            throw new IllegalArgumentException("外部红冲只能新增经核原分录");
        }
        if (!insert && creatorUserId != null) throw new IllegalArgumentException("不能重写凭证制单主体");
        if (insert) record = record.withEverPosted(false);
        if (scope == null) return voucherRepository.save(record);
        if (insert) record = record.withFormalNo(null, null);
        requirePostingHistoryKnown(record);
        if (insert && record.voucherTypeId() == null) record = bindVoucherType(scope, record, null);
        boolean posting = Boolean.TRUE.equals(record.everPosted());
        if (posting && (!"已记账".equals(record.status()) || record.sequenceNo() == null || record.sequenceNo() <= 0 || record.voucherTypeId() == null)
            || !posting && record.sequenceNo() != null) throw unresolvedNumberScope();
        VoucherCoreRow.Voucher row = new VoucherCoreRow.Voucher();
        if (!insert) row.voucherId = record.voucherId();
        row.year = record.year();
        row.month = record.month();
        if (insert) {
            row.periodId = requireVoucherPeriodId(scope, record.year(), record.month());
        } else if (replaceEntries) {
            var stored = requireFixedVoucherRow(scope, record.voucherId());
            if (stored.year == null || stored.month == null
                || !java.util.Arrays.equals(stored.periodId, requireVoucherPeriodId(scope, stored.year, stored.month))) {
                throw unresolvedNumberScope();
            }
            row.periodId = stored.year == record.year() && stored.month == record.month()
                ? stored.periodId : requireVoucherPeriodId(scope, record.year(), record.month());
        }
        row.versionCode = record.versionCode();
        row.voucherType = record.voucherType();
        row.voucherTypeId = record.voucherTypeId();
        row.sequenceNo = record.sequenceNo();
        row.internalNo = record.internalNo();
        row.formalNo = record.formalNo();
        row.voucherDate = record.voucherDate();
        row.summary = record.summary();
        row.source = record.source();
        row.sourceNo = record.sourceNo();
        row.sourceVersion = record.sourceVersion();
        row.attachmentCount = record.attachmentCount();
        row.status = record.status();
        row.createdBy = record.createdBy();
        row.creatorUserId = creatorUserId;
        row.reviewedBy = record.reviewedBy();
        row.postedBy = record.postedBy();
        row.createdAt = record.createdAt() == null ? null : record.createdAt().toString();
        row.reviewedAt = record.reviewedAt() == null ? null : record.reviewedAt().toString();
        row.postedAt = record.postedAt() == null ? null : record.postedAt().toString();
        row.submissionVersion = record.submissionVersion();
        row.everPosted = Boolean.TRUE.equals(record.everPosted()) ? 1 : 0;
        row.manualDraftCreation = manualCreation;
        row.expectedDraftRevision = expectedDraftRevision;
        row.advanceDraftRevision = !insert && (replaceEntries || expectedDraftRevision != null);
        row.entriesIsNull = record.entries() == null ? 1 : 0;
        int affected;
        if (scope instanceof ExternalVoucherWriteScope external) {
            affected = insert ? voucherCoreMapper.insertVoucher(external, row)
                : voucherCoreMapper.updateVoucher(external, row);
        } else if (scope instanceof VoucherBusinessScope business) {
            affected = insert ? voucherCoreMapper.insertVoucher(business, row)
                : voucherCoreMapper.updateVoucher(business, row);
        } else throw new IllegalArgumentException("凭证固定写入作用域无效");
        if (affected != 1) throw new IllegalStateException("凭证固定表主档写入数量不符");
        if (row.voucherId == null || row.voucherId <= 0) throw new IllegalStateException("凭证固定表未返回主档ID");
        if (insert) record = record.withBusinessNo(voucherCoreMapper.reserveVoucherBusinessNumber(scope, row.voucherId));
        if (!insert && !replaceEntries) return record;
        if (!insert) {
            if (scope instanceof ExternalVoucherWriteScope external) {
                voucherCoreMapper.deleteVoucherEntries(external, row.voucherId);
            } else voucherCoreMapper.deleteVoucherEntries((VoucherBusinessScope) scope, row.voucherId);
        }
        if (record.entries() == null) return record.withPersistedIdentifiers(row.voucherId, null);
        List<VoucherEntryRecord> persistedEntries = new ArrayList<>();
        for (int index = 0; index < record.entries().size(); index++) {
            VoucherEntryRecord entry = record.entries().get(index);
            VoucherCoreRow.Entry entryRow = new VoucherCoreRow.Entry();
            entryRow.voucherId = row.voucherId;
            entryRow.entryOrdinal = index + 1;
            entryRow.lineNo = entry.lineNo();
            entryRow.subjectCode = entry.subjectCode();
            entryRow.subjectName = entry.subjectName();
            entryRow.summary = entry.summary();
            entryRow.debitAmount = entry.debitAmount();
            entryRow.creditAmount = entry.creditAmount();
            entryRow.cashFlowItemKey = entry.cashFlowItemKey();
            entryRow.sourceLineNo = entry.sourceLineNo();
            entryRow.sourceAggregationKey = entry.sourceAggregationKey();
            entryRow.sourceRuleEntrySequence = entry.sourceRuleEntrySequence();
            entryRow.auxiliariesIsNull = entry.auxiliaries() == null ? 1 : 0;
            entryRow.sourceLineNosIsNull = entry.sourceLineNos() == null ? 1 : 0;
            int entryCount = scope instanceof ExternalVoucherWriteScope external
                ? voucherCoreMapper.insertEntry(external, entryRow)
                : voucherCoreMapper.insertEntry((VoucherBusinessScope) scope, entryRow);
            if (entryCount != 1) throw new IllegalStateException("凭证分录固定表写入数量不符");
            if (entryRow.entryId == null || entryRow.entryId <= 0) throw new IllegalStateException("凭证固定表未返回分录ID");
            writeEntryCombinations(scope, entryRow.entryId, entry.combinations(), externalRedReversal);
            if (entry.auxiliaries() != null) {
                for (int auxIndex = 0; auxIndex < entry.auxiliaries().size(); auxIndex++) {
                    VoucherEntryAuxiliaryRecord auxiliary = entry.auxiliaries().get(auxIndex);
                    VoucherCoreRow.EntryAuxiliary auxiliaryRow = new VoucherCoreRow.EntryAuxiliary();
                    auxiliaryRow.entryId = entryRow.entryId;
                    auxiliaryRow.auxiliaryOrdinal = auxIndex + 1;
                    auxiliaryRow.dimCode = auxiliary.dimCode();
                    auxiliaryRow.dimName = auxiliary.dimName();
                    auxiliaryRow.valueCode = auxiliary.valueCode();
                    auxiliaryRow.valueName = auxiliary.valueName();
                    int auxiliaryCount = scope instanceof ExternalVoucherWriteScope external
                        ? voucherCoreMapper.insertEntryAuxiliary(external, auxiliaryRow)
                        : voucherCoreMapper.insertEntryAuxiliary((VoucherBusinessScope) scope, auxiliaryRow);
                    if (auxiliaryCount != 1) {
                        throw new IllegalStateException("凭证辅助项固定表写入数量不符");
                    }
                }
            }
            if (entry.sourceLineNos() != null) {
                for (int sourceIndex = 0; sourceIndex < entry.sourceLineNos().size(); sourceIndex++) {
                    VoucherCoreRow.EntrySourceLine sourceRow = new VoucherCoreRow.EntrySourceLine();
                    sourceRow.entryId = entryRow.entryId;
                    sourceRow.sourceOrdinal = sourceIndex + 1;
                    sourceRow.sourceLineNo = entry.sourceLineNos().get(sourceIndex);
                    int sourceLineCount = scope instanceof ExternalVoucherWriteScope external
                        ? voucherCoreMapper.insertEntrySourceLine(external, sourceRow)
                        : voucherCoreMapper.insertEntrySourceLine((VoucherBusinessScope) scope, sourceRow);
                    if (sourceLineCount != 1) {
                        throw new IllegalStateException("凭证来源行固定表写入数量不符");
                    }
                }
            }
            persistedEntries.add(new VoucherEntryRecord(entryRow.entryId, row.voucherId, entry.lineNo(),
                entry.subjectCode(), entry.subjectName(), entry.summary(), entry.debitAmount(), entry.creditAmount(),
                entry.auxiliaries(), entry.cashFlowItemKey(), entry.sourceLineNo(), entry.sourceAggregationKey(),
                entry.sourceRuleEntrySequence(), entry.sourceLineNos(), entry.combinations()));
        }
        return record.withPersistedIdentifiers(row.voucherId, persistedEntries);
    }

    private void writeEntryCombinations(Object scope, Long entryId, List<VoucherEntryCombination> combinations,
        boolean externalRedReversal) {
        if (combinations == null) return;
        if (!(scope instanceof VoucherBusinessScope) && !externalRedReversal) {
            throw new TenantLifecycleFenceException("该凭证来源尚无完整组合写入及引用资格");
        }
        for (int index = 0; index < combinations.size(); index++) {
            var combination = combinations.get(index);
            var row = new VoucherCoreRow.EntryCombination();
            row.entryId = entryId;
            row.combinationOrdinal = index + 1;
            row.combinationKey = combination.key();
            row.debit = combination.debit();
            row.credit = combination.credit();
            if (voucherCoreMapper.insertEntryCombination(scope, row) != 1 || row.combinationId == null || row.combinationId <= 0) {
                throw new IllegalStateException("凭证组合写入或原ID确认失败");
            }
            for (var item : combination.items()) {
                row.dimTypeId = item.dimTypeId();
                row.valueId = Long.valueOf(item.valueId());
                row.dimCode = item.dimCode();
                row.dimName = item.dimName();
                row.valueCode = item.valueCode();
                row.valueName = item.valueName();
                if (voucherCoreMapper.insertEntryCombinationValue(scope, row) != 1) {
                    throw new IllegalStateException("凭证组合值写入数量不符");
                }
            }
        }
    }

    private VoucherLinkStatusChange updateVoucherLinkStatus(VoucherBusinessScope scope, long voucherId, String status) {
        if (scope == null) {
            if (tenantTableRouteService != null) {
                throw new IllegalStateException("凭证关联状态更新需要当前凭证业务范围");
            }
            businessVoucherLinkService.updateVoucherStatus(voucherId, status);
            return null;
        }
        return businessVoucherLinkService.updateVoucherStatus(scope, voucherId, status);
    }

    private VoucherLinkStatusChange updateVoucherLinkStatus(ExternalVoucherWriteScope scope, long voucherId, String status) {
        return businessVoucherLinkService.updateVoucherStatus(scope, voucherId, status);
    }

    private TenantVoucherAuditWriter.PendingAudit beginVoucherAudit(VoucherBusinessScope scope) {
        return beginVoucherAudit(scope, null);
    }

    private TenantVoucherAuditWriter.PendingAudit beginVoucherAudit(VoucherBusinessScope scope, HomeVoucherArchive archive) {
        if (scope == null) return null;
        if (voucherAuditWriter == null || voucherSessions == null) {
            throw new IllegalStateException("凭证同事务审计未初始化");
        }
        scope.requireSourceSession(voucherSessions);
        return voucherAuditWriter.begin(scope, archive);
    }

    private void requireVoucherConfigurationAudit(VoucherBusinessScope scope) {
        if (voucherConfigurationAuditWriter == null || voucherSessions == null) {
            throw new IllegalStateException("凭证配置成功审计未初始化");
        }
        scope.requireSourceSession(voucherSessions);
    }

    private TenantBusinessAuditWriter.Context beginVoucherConfigurationAudit(VoucherBusinessScope scope,
        String action, String targetType, String targetCode) {
        requireVoucherConfigurationAudit(scope);
        return voucherConfigurationAuditWriter.begin(tenantTableRouteService.currentVoucherConfigurationAuditAppend(scope),
            new TenantBusinessAuditWriter.ActionFacts("07", action, targetType, targetCode, action));
    }

    private void requireExternalCreator(ExternalVoucherWriteScope scope, long voucherId) {
        if (!Objects.equals(externalVoucherCreator(scope, voucherId), scope.auditIdentity().operatorUserId())) {
            throw new IllegalStateException("外部凭证写后制单主体不一致");
        }
    }

    private Long externalVoucherCreator(ExternalVoucherWriteScope scope, long voucherId) {
        var row = voucherCoreMapper.findVoucherRow(scope, voucherId)
            .orElseThrow(() -> new IllegalStateException("外部凭证制单主体不可核"));
        if (!Long.valueOf(voucherId).equals(row.voucherId)
            || row.creatorUserId != null && row.creatorUserId <= 0) {
            throw new IllegalStateException("外部凭证制单主体事实无效");
        }
        return row.creatorUserId;
    }

    private void requireEditableFields(VoucherBusinessScope scope, Long creatorUserId,
        Map<String, Set<String>> changedByResource) {
        requireEditableFields(scope, creatorUserId, changedByResource, Set.of());
    }

    private void requireEditableFields(VoucherBusinessScope scope, Long creatorUserId,
        Map<String, Set<String>> submittedByResource, Set<String> unchangedEntryAmounts) {
        if (scope == null || submittedByResource.isEmpty()) return;
        try {
            Map<String, Set<String>> sensitiveByResource = new LinkedHashMap<>();
            for (var group : submittedByResource.entrySet()) {
                if (!VoucherAuditFieldCatalog.fields(group.getKey()).containsAll(group.getValue())) {
                    throw new IllegalStateException("凭证修改字段未登记");
                }
                Set<String> sensitive = new java.util.LinkedHashSet<>(group.getValue());
                sensitive.retainAll(VoucherAuditFieldCatalog.configurableSensitiveFields(group.getKey()));
                if (!sensitive.isEmpty()) sensitiveByResource.put(group.getKey(), Set.copyOf(sensitive));
            }
            if (sensitiveByResource.isEmpty()) return;
            if (voucherFieldPermissions == null || voucherSessions == null) {
                throw new IllegalStateException("凭证字段权限来源未装配");
            }
            JwtUserPrincipal principal = permissionService.currentPrincipal();
            if (principal == null || principal.isCrossTenant() || !scope.getTenantCode().equals(principal.homeTenantCode())) {
                throw new IllegalStateException("凭证字段权限主体不一致");
            }
            String action = switch (scope.getFieldWriteAction()) {
                case VOUCHER_CREATE -> "voucher:create";
                case VOUCHER_SUBMIT -> "voucher:submit";
                case VOUCHER_IMPORT -> "voucher:import";
                case VOUCHER_EDIT -> "voucher:edit";
                case VOUCHER_REVIEW -> "voucher:review";
                case VOUCHER_POST -> "voucher:post";
                case VOUCHER_VOID -> "voucher:void";
                case VOUCHER_RESTORE -> "voucher:restore";
                case VOUCHER_DELETE -> "voucher:delete";
                case ENTRY_TEMPLATE_MANAGE, ENTRY_TEMPLATE_ARCHIVE -> "voucher_template:manage";
                default -> throw new IllegalStateException("凭证字段权限动作未登记");
            };
            for (var group : sensitiveByResource.entrySet()) {
                Set<String> sensitive = group.getValue();
                scope.checkCurrentAction();
                var facts = voucherFieldPermissions.readCurrentVoucherFieldFacts(
                    scope, action, group.getKey(), sensitive, voucherSessions);
                Set<Long> applicable = new java.util.TreeSet<>();
                for (var role : facts.grant().grantingRoles()) {
                    if (role.roleId() == null || role.roleId() <= 0 || !role.enabled()
                        || !role.permissions().contains(action) || role.dataScope() == null) {
                        throw new IllegalStateException("凭证字段动作角色事实无效");
                    }
                    if (role.dataScope() == com.fms.role.DataScope.ALL) applicable.add(role.roleId());
                    else if (role.dataScope() == com.fms.role.DataScope.SELF) {
                        if (creatorUserId == null) throw new IllegalStateException("凭证创建人未知，字段范围不可核");
                        if (creatorUserId.longValue() == principal.userId()) applicable.add(role.roleId());
                    } else throw new IllegalStateException("凭证字段数据范围未登记");
                }
                if (applicable.isEmpty()) throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
                var policy = com.fms.auth.RoleFieldPermissionPolicy.resolve(
                    group.getKey(), applicable, sensitive, facts.rules());
                for (String field : sensitive) {
                    FieldAccessLevel level = policy.access(field);
                    boolean unchangedAmount = (VoucherAuditFieldCatalog.ENTRY.equals(group.getKey())
                        || VoucherAuditFieldCatalog.TEMPLATE_LINE.equals(group.getKey()))
                        && unchangedEntryAmounts.contains(field);
                    if (!level.canEdit() && !(unchangedAmount && level.canReadPlain())) {
                        throw new BusinessException(3001, "字段当前不可编辑", HttpStatus.FORBIDDEN);
                    }
                }
                scope.checkCurrentAction();
            }
        } catch (RuntimeException | Error failure) {
            try { scope.failAuditWrite(); }
            catch (RuntimeException | Error closeFailure) { if (failure != closeFailure) failure.addSuppressed(closeFailure); }
            throw failure;
        }
    }

    private static Set<String> unchangedDraftAmounts(List<VoucherEntryRecord> before, List<VoucherEntryRecord> after) {
        if (before == null || before.size() != after.size()) return Set.of();
        Set<String> unchanged = new java.util.HashSet<>(Set.of("debitAmount", "creditAmount"));
        for (int i = 0; i < before.size(); i++) {
            VoucherEntryRecord previous = before.get(i);
            VoucherEntryRecord next = after.get(i);
            if (previous.lineNo() != next.lineNo()) return Set.of();
            if (!sameAmount(previous.debitAmount(), next.debitAmount())
                || !sameCombinationAmounts(previous.combinations(), next.combinations(), VoucherEntryCombination::debit)) {
                unchanged.remove("debitAmount");
            }
            if (!sameAmount(previous.creditAmount(), next.creditAmount())
                || !sameCombinationAmounts(previous.combinations(), next.combinations(), VoucherEntryCombination::credit)) {
                unchanged.remove("creditAmount");
            }
        }
        return unchanged;
    }

    private static boolean sameCombinationAmounts(List<VoucherEntryCombination> before, List<VoucherEntryCombination> after,
        Function<VoucherEntryCombination, BigDecimal> amount) {
        if (before == null || after == null) return before == after;
        if (before.size() != after.size()) return false;
        Map<String, BigDecimal> previousAmounts = new LinkedHashMap<>();
        for (var combination : before) {
            if (previousAmounts.putIfAbsent(combination.key(), amount.apply(combination)) != null) {
                throw new IllegalStateException("原凭证组合金额事实重复");
            }
        }
        for (var combination : after) {
            BigDecimal previous = previousAmounts.remove(combination.key());
            if (previous == null || !sameAmount(previous, amount.apply(combination))) return false;
        }
        return previousAmounts.isEmpty();
    }

    private void prepareVoucherAudit(TenantVoucherAuditWriter.PendingAudit pending, VoucherBusinessScope scope,
        VoucherAuditOperation operation, VoucherRecord before, VoucherRecord after) {
        prepareVoucherAudit(pending, scope, operation, before, after, null);
    }

    private void prepareVoucherAudit(TenantVoucherAuditWriter.PendingAudit pending, VoucherBusinessScope scope,
        VoucherAuditOperation operation, VoucherRecord before, VoucherRecord after, String operationReason) {
        prepareVoucherAudit(pending, scope, operation, before, after, operationReason, List.of());
    }

    private void prepareVoucherAudit(TenantVoucherAuditWriter.PendingAudit pending, VoucherBusinessScope scope,
        VoucherAuditOperation operation, VoucherRecord before, VoucherRecord after, String operationReason,
        List<VoucherLinkStatusChange> links) {
        if (scope == null) return;
        VoucherRecord actual = requirePersistedVoucher(scope, after, operation != VoucherAuditOperation.SUBMIT);
        if (operation == VoucherAuditOperation.IMPORT) requireImportedVoucherFacts(actual);
        Long beforeCreator = before == null ? null : scope.targetCreatorUserId();
        Long afterCreator = operation.createsDraft() || operation == VoucherAuditOperation.RED_REVERSAL
            ? pending.creatorUserId() : beforeCreator;
        var persisted = voucherCoreMapper.findVoucherRow(scope, actual.voucherId())
            .orElseThrow(() -> new IllegalStateException("凭证写后制单主体不可核"));
        if (!Objects.equals(afterCreator, persisted.creatorUserId)) {
            throw new IllegalStateException("凭证写后制单主体不一致");
        }
        boolean detail = operation.createsDraft() || operation == VoucherAuditOperation.UPDATE
            || operation == VoucherAuditOperation.RED_REVERSAL;
        ObjectNode beforeSnapshot = voucherAuditSnapshot(before, beforeCreator, detail);
        ObjectNode afterSnapshot = voucherAuditSnapshot(actual, afterCreator, detail);
        retainChangedAuditFields(beforeSnapshot, afterSnapshot, operation == VoucherAuditOperation.RED_REVERSAL);
        recordVoucherLinkStatuses(beforeSnapshot, afterSnapshot, actual.voucherId(), links);
        if (operation == VoucherAuditOperation.RETURN || operation == VoucherAuditOperation.CANCEL_REVIEW) {
            recordReviewReturnDetails(afterSnapshot, actual.submissionVersion(), operationReason);
        } else if (operation == VoucherAuditOperation.UPDATE && operationReason != null) {
            afterSnapshot.put("auxiliarySupplementReason", operationReason);
        }
        long eventTarget = actual.voucherId();
        if (operation == VoucherAuditOperation.RED_REVERSAL) {
            if (before == null || before.voucherId() <= 0 || before.voucherId() == actual.voucherId()) {
                throw new IllegalStateException("红冲原凭证与新凭证事实无效");
            }
            eventTarget = before.voucherId();
        }
        pending.prepare(new VoucherAuditIntent(scope, operation, actual.voucherId(), eventTarget,
            beforeSnapshot.toString(), afterSnapshot.toString(), voucherAuditSourceIdentity(operation, before, actual)));
    }

    private static void recordVoucherLinkStatuses(ObjectNode before, ObjectNode after, long voucherId,
        List<VoucherLinkStatusChange> links) {
        if (links.isEmpty()) return;
        if (links.size() == 1) {
            recordVoucherLinkStatus(before, after, voucherId, links.getFirst());
            return;
        }
        var beforeLinks = ((ObjectNode) before.path("fields").path(VoucherAuditFieldCatalog.VOUCHER)).putArray("businessLinks");
        var afterLinks = ((ObjectNode) after.path("fields").path(VoucherAuditFieldCatalog.VOUCHER)).putArray("businessLinks");
        for (var link : links) {
            String linkId = voucherLinkAuditId(link, voucherId);
            beforeLinks.addObject().put("businessLinkId", linkId).put("businessLinkStatus", link.before().linkStatus());
            afterLinks.addObject().put("businessLinkId", linkId).put("businessLinkStatus", link.after().linkStatus());
        }
    }

    private static void recordVoucherLinkStatus(ObjectNode before, ObjectNode after, long voucherId,
        VoucherLinkStatusChange link) {
        if (link == null) return;
        String linkId = voucherLinkAuditId(link, voucherId);
        ((ObjectNode) before.path("fields").path(VoucherAuditFieldCatalog.VOUCHER))
            .put("businessLinkId", linkId).put("businessLinkStatus", link.before().linkStatus());
        ((ObjectNode) after.path("fields").path(VoucherAuditFieldCatalog.VOUCHER))
            .put("businessLinkId", linkId).put("businessLinkStatus", link.after().linkStatus());
    }

    private static String voucherLinkAuditId(VoucherLinkStatusChange link, long voucherId) {
        if (link.before().voucherId() != voucherId || link.after().voucherId() != voucherId
            || link.before().linkId() != link.after().linkId()) {
            throw new TenantLifecycleFenceException("凭证关联审计与实际目标不一致");
        }
        return Long.toString(link.after().linkId());
    }

    private static void requireImportedVoucherFacts(VoucherRecord actual) {
        if (!"导入".equals(actual.source()) || !"草稿".equals(actual.status()) || actual.entries().isEmpty()) {
            throw new IllegalStateException("导入凭证写后来源或草稿状态不可核");
        }
        Set<String> sourceLines = new HashSet<>();
        for (var entry : actual.entries()) {
            String sourceLine = entry.sourceLineNo();
            if (sourceLine == null || sourceLine.isBlank() || !sourceLines.add(sourceLine)
                || !List.of(sourceLine).equals(entry.sourceLineNos())) {
                throw new IllegalStateException("导入凭证写后来源行不可核");
            }
        }
    }

    private static AuditEventIdentity voucherAuditSourceIdentity(VoucherAuditOperation operation, VoucherRecord before,
        VoucherRecord actual) {
        String businessNo = actual.businessNo();
        return switch (operation) {
            case CREATE, IMPORT -> issuedVoucherAuditIdentity("voucher.creation.v1", businessNo);
            case RED_REVERSAL -> issuedVoucherAuditIdentity("voucher.red-reversal.v1", businessNo);
            case SUBMIT -> {
                requireSameVoucherAuditSource(before, actual);
                if (!"草稿".equals(before.status()) || !"待复核".equals(actual.status())
                    || before.submissionVersion() < 0 || actual.submissionVersion() != (long) before.submissionVersion() + 1) {
                    throw new IllegalStateException("凭证提交复核的实际版本不可核");
                }
                yield voucherReviewAuditIdentity(operation, businessNo, actual.submissionVersion());
            }
            case REVIEW, RETURN, CANCEL_REVIEW -> {
                requireSameVoucherAuditSource(before, actual);
                String expectedBefore = operation == VoucherAuditOperation.CANCEL_REVIEW ? "已审核" : "待复核";
                String expectedAfter = operation == VoucherAuditOperation.REVIEW ? "已审核" : "草稿";
                if (!expectedBefore.equals(before.status()) || !expectedAfter.equals(actual.status())
                    || before.submissionVersion() < 0 || before.submissionVersion() != actual.submissionVersion()) {
                    throw new IllegalStateException("凭证复核处理的实际版本不可核");
                }
                yield voucherReviewAuditIdentity(operation, businessNo, actual.submissionVersion());
            }
            case POST -> {
                requireSameVoucherAuditSource(before, actual);
                if (!"已审核".equals(before.status()) || !Boolean.FALSE.equals(before.everPosted())
                    || hasPostingEvidence(before) || !"已记账".equals(actual.status())
                    || !Boolean.TRUE.equals(actual.everPosted()) || actual.postedAt() == null
                    || actual.formalNo() == null || actual.formalNo().isBlank()
                    || actual.sequenceNo() == null || actual.sequenceNo() <= 0) {
                    throw new IllegalStateException("凭证首次记账的实际状态和正式号不可核");
                }
                yield voucherPostingAuditIdentity(businessNo);
            }
            default -> null;
        };
    }

    private static AuditEventIdentity voucherPostingAuditIdentity(String businessNo) {
        return businessNo == null ? null : issuedVoucherAuditIdentity("voucher.posting.v1", businessNo);
    }

    private static AuditEventIdentity voucherReviewAuditIdentity(VoucherAuditOperation operation, String businessNo,
        int submissionVersion) {
        String namespace = switch (operation) {
            case SUBMIT -> "voucher.review-submission.v1";
            case REVIEW -> "voucher.review-approved.v1";
            case RETURN -> "voucher.review-returned.v1";
            case CANCEL_REVIEW -> "voucher.review-cancelled.v1";
            default -> throw new IllegalArgumentException("凭证复核审计动作不一致");
        };
        return businessNo == null ? null : new AuditEventIdentity(namespace,
            requireIssuedVoucherBusinessNo(businessNo) + "/" + submissionVersion, null);
    }

    private static void requireSameVoucherAuditSource(VoucherRecord before, VoucherRecord after) {
        if (before == null || before.voucherId() != after.voucherId()
            || !Objects.equals(before.businessNo(), after.businessNo())) {
            throw new IllegalStateException("凭证审计前后对象身份不一致");
        }
    }

    private VoucherRecord requirePersistedVoucher(Object scope, VoucherRecord expected) {
        return requirePersistedVoucher(scope, expected, true);
    }

    private VoucherRecord requirePersistedVoucher(Object scope, VoucherRecord expected, boolean checkPeriodId) {
        VoucherCoreRow.Voucher row = requireFixedVoucherRow(scope, expected.voucherId());
        VoucherRecord actual = scope instanceof VoucherBusinessScope business ? fixedTableRecord(business, row)
            : fixedTableRecord((ExternalVoucherWriteScope) scope, row);
        if ((checkPeriodId && !java.util.Arrays.equals(requireVoucherPeriodId(scope, expected.year(), expected.month()), row.periodId))
            || !sameVoucher(expected, actual)) {
            throw new IllegalStateException("凭证写入后事实与目标不一致");
        }
        return actual;
    }

    private VoucherCoreRow.Voucher requireFixedVoucherRow(Object scope, long voucherId) {
        java.util.Optional<VoucherCoreRow.Voucher> row;
        if (scope instanceof VoucherBusinessScope business) row = voucherCoreMapper.findVoucherRow(business, voucherId);
        else if (scope instanceof ExternalVoucherWriteScope external) row = voucherCoreMapper.findVoucherRow(external, voucherId);
        else throw new IllegalArgumentException("凭证固定读取作用域无效");
        return row.orElseThrow(() -> new IllegalStateException("凭证主档不存在"));
    }

    private static boolean sameVoucher(VoucherRecord left, VoucherRecord right) {
        if (left == null || right == null || left.voucherId() != right.voucherId()
            || !Objects.equals(left.tenantCode(), right.tenantCode()) || left.year() != right.year()
            || left.month() != right.month() || !Objects.equals(left.versionCode(), right.versionCode())
            || !Objects.equals(left.voucherType(), right.voucherType())
            || !Objects.equals(left.voucherTypeId(), right.voucherTypeId()) || !Objects.equals(left.sequenceNo(), right.sequenceNo())
            || !Objects.equals(left.internalNo(), right.internalNo()) || !Objects.equals(left.formalNo(), right.formalNo())
            || !Objects.equals(left.businessNo(), right.businessNo())
            || !Objects.equals(left.voucherDate(), right.voucherDate()) || !Objects.equals(left.summary(), right.summary())
            || !Objects.equals(left.attachmentCount(), right.attachmentCount())
            || !Objects.equals(left.source(), right.source()) || !Objects.equals(left.sourceNo(), right.sourceNo())
            || !Objects.equals(left.sourceVersion(), right.sourceVersion()) || !Objects.equals(left.status(), right.status())
            || !Objects.equals(left.createdBy(), right.createdBy()) || !Objects.equals(left.reviewedBy(), right.reviewedBy())
            || !Objects.equals(left.postedBy(), right.postedBy()) || !Objects.equals(left.createdAt(), right.createdAt())
            || !Objects.equals(left.reviewedAt(), right.reviewedAt()) || !Objects.equals(left.postedAt(), right.postedAt())
            || left.submissionVersion() != right.submissionVersion()
            || !Objects.equals(left.everPosted(), right.everPosted())) return false;
        return sameVoucherEntries(left.entries(), right.entries(), true);
    }

    private static boolean sameVoucherEntries(List<VoucherEntryRecord> left, List<VoucherEntryRecord> right,
        boolean comparePersistedFacts) {
        if (left == right) return true;
        if (left == null || right == null || left.size() != right.size()) return false;
        for (int i = 0; i < left.size(); i++) {
            VoucherEntryRecord a = left.get(i), b = right.get(i);
            if (a.lineNo() != b.lineNo() || !Objects.equals(a.subjectCode(), b.subjectCode())
                || !Objects.equals(a.summary(), b.summary()) || !sameAmount(a.debitAmount(), b.debitAmount())
                || !sameAmount(a.creditAmount(), b.creditAmount())
                || !Objects.equals(a.cashFlowItemKey(), b.cashFlowItemKey())) return false;
            if (comparePersistedFacts) {
                if (a.entryId() != b.entryId() || a.voucherId() != b.voucherId()
                    || !Objects.equals(a.subjectName(), b.subjectName()) || !Objects.equals(a.auxiliaries(), b.auxiliaries())
                    || !Objects.equals(a.combinations(), b.combinations())
                    || !Objects.equals(a.sourceLineNo(), b.sourceLineNo())
                    || !Objects.equals(a.sourceAggregationKey(), b.sourceAggregationKey())
                    || !Objects.equals(a.sourceRuleEntrySequence(), b.sourceRuleEntrySequence())
                    || !Objects.equals(a.sourceLineNos(), b.sourceLineNos())) return false;
            } else if (!sameLegacyAuxiliarySelections(a.auxiliaries(), b.auxiliaries())
                || !sameCombinationSelections(a.combinations(), b.combinations())) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameLegacyAuxiliarySelections(List<VoucherEntryAuxiliaryRecord> before,
        List<VoucherEntryAuxiliaryRecord> after) {
        if (before == after) return true;
        if (before == null || before.isEmpty()) return after == null || after.isEmpty();
        if (after == null || before.size() != after.size()) return false;
        for (int index = 0; index < before.size(); index++) {
            var original = before.get(index);
            var submitted = after.get(index);
            if (!Objects.equals(original.dimCode(), submitted.dimCode())
                || !Objects.equals(original.valueCode(), submitted.valueCode())) return false;
        }
        return true;
    }

    private static boolean sameCombinationSelections(List<VoucherEntryCombination> before, List<VoucherEntryCombination> after) {
        if (before == after) return true;
        if (before == null || after == null || before.size() != after.size()) return false;
        for (int index = 0; index < before.size(); index++) {
            var original = before.get(index);
            var submitted = after.get(index);
            if (!sameAmount(original.debit(), submitted.debit()) || !sameAmount(original.credit(), submitted.credit())
                || original.items().size() != submitted.items().size()) return false;
            for (int itemIndex = 0; itemIndex < original.items().size(); itemIndex++) {
                var oldItem = original.items().get(itemIndex);
                var newItem = submitted.items().get(itemIndex);
                if (!Objects.equals(oldItem.dimTypeId(), newItem.dimTypeId())
                    || !Objects.equals(oldItem.valueId(), newItem.valueId())) return false;
            }
        }
        return true;
    }

    private static boolean sameAmount(BigDecimal left, BigDecimal right) {
        return left == null ? right == null : right != null && left.compareTo(right) == 0;
    }

    private static ObjectNode voucherAuditSnapshot(VoucherRecord voucher, Long creatorUserId, boolean detail) {
        ObjectNode result = AUDIT_JSON.createObjectNode();
        result.put("format", "voucher_audit_v1");
        result.put("resource", VoucherAuditFieldCatalog.VOUCHER);
        result.put("exists", voucher != null);
        ObjectNode fields = result.putObject("fields");
        if (voucher == null) return result;
        result.put("voucherId", Long.toString(voucher.voucherId()));
        if (creatorUserId == null) result.putNull("creatorUserId");
        else result.put("creatorUserId", Long.toString(creatorUserId));
        ObjectNode header = fields.putObject(VoucherAuditFieldCatalog.VOUCHER);
        if (voucher.businessNo() != null) header.put("businessNo", voucher.businessNo());
        if (voucher.voucherTypeId() != null) header.put("voucherTypeId", voucher.voucherTypeId());
        if (voucher.sequenceNo() != null) header.put("sequenceNo", voucher.sequenceNo());
        header.put("status", voucher.status());
        header.put("formalNo", voucher.formalNo());
        header.put("submissionVersion", voucher.submissionVersion());
        if (voucher.everPosted() == null) header.putNull("everPosted"); else header.put("everPosted", voucher.everPosted());
        header.put("reviewedBy", voucher.reviewedBy());
        header.put("reviewedAt", voucher.reviewedAt() == null ? null : voucher.reviewedAt().toString());
        header.put("postedBy", voucher.postedBy());
        header.put("postedAt", voucher.postedAt() == null ? null : voucher.postedAt().toString());
        if (!detail) return result;
        header.put("year", voucher.year());
        header.put("month", voucher.month());
        header.put("versionCode", voucher.versionCode());
        header.put("voucherType", voucher.voucherType());
        header.put("internalNo", voucher.internalNo());
        if (voucher.voucherDate() == null) header.putNull("voucherDate");
        else header.put("voucherDate", voucher.voucherDate().toString());
        header.put("summary", voucher.summary());
        header.put("attachmentCount", voucher.attachmentCount());
        header.put("source", voucher.source());
        header.put("sourceNo", voucher.sourceNo());
        header.put("sourceVersion", voucher.sourceVersion());
        header.put("createdBy", voucher.createdBy());
        header.put("createdAt", voucher.createdAt() == null ? null : voucher.createdAt().toString());
        ObjectNode lines = fields.putObject(VoucherAuditFieldCatalog.ENTRY);
        if (voucher.entries() == null) {
            for (String field : VoucherAuditFieldCatalog.fields(VoucherAuditFieldCatalog.ENTRY)) lines.putNull(field);
            return result;
        }
        var ids = lines.putArray("entryId");
        var numbers = lines.putArray("lineNo");
        var subjects = lines.putArray("subjectCode");
        var subjectNames = lines.putArray("subjectName");
        var summaries = lines.putArray("summary");
        var debits = lines.putArray("debitAmount");
        var credits = lines.putArray("creditAmount");
        var cashFlows = lines.putArray("cashFlowItemKey");
        var auxiliaries = lines.putArray("auxiliaries");
        var sourceLines = lines.putArray("sourceLineNo");
        var sourceGroups = lines.putArray("sourceAggregationKey");
        var sourceSequences = lines.putArray("sourceRuleEntrySequence");
        var sourceLineSets = lines.putArray("sourceLineNos");
        for (VoucherEntryRecord entry : voucher.entries()) {
            ids.add(Long.toString(entry.entryId()));
            numbers.add(entry.lineNo());
            subjects.add(entry.subjectCode());
            subjectNames.add(entry.subjectName());
            summaries.add(entry.summary());
            addEntryAuditAmount(debits, entry, true);
            addEntryAuditAmount(credits, entry, false);
            cashFlows.add(entry.cashFlowItemKey());
            sourceLines.add(entry.sourceLineNo());
            sourceGroups.add(entry.sourceAggregationKey());
            if (entry.sourceRuleEntrySequence() == null) sourceSequences.addNull();
            else sourceSequences.add(entry.sourceRuleEntrySequence());
            if (entry.sourceLineNos() == null) sourceLineSets.addNull();
            else {
                var values = sourceLineSets.addArray();
                entry.sourceLineNos().forEach(values::add);
            }
            if (entry.combinations() != null) {
                var groups = auxiliaries.addArray();
                for (var combination : entry.combinations()) {
                    JsonNode items = AUDIT_JSON.valueToTree(combination.items());
                    groups.add(items);
                }
            } else if (entry.auxiliaries() == null) auxiliaries.addNull();
            else {
                var values = auxiliaries.addArray();
                for (VoucherEntryAuxiliaryRecord item : entry.auxiliaries()) {
                    ObjectNode value = values.addObject();
                    value.put("dimCode", item.dimCode());
                    value.put("dimName", item.dimName());
                    value.put("valueCode", item.valueCode());
                    value.put("valueName", item.valueName());
                }
            }
        }
        return result;
    }

    private static void addEntryAuditAmount(ArrayNode amountFields, VoucherEntryRecord entry, boolean debit) {
        BigDecimal amount = debit ? entry.debitAmount() : entry.creditAmount();
        if (entry.combinations() == null) {
            if (amount == null) amountFields.addNull(); else amountFields.add(amount.toPlainString());
            return;
        }
        var item = amountFields.addObject();
        item.put("total", amount.toPlainString());
        var amounts = item.putArray("combinations");
        for (var combination : entry.combinations()) {
            amounts.add((debit ? combination.debit() : combination.credit()).toPlainString());
        }
    }

    private static ObjectNode templateAuditSnapshot(VoucherCoreRow.EntryTemplate template,
        List<VoucherTemplateEntryResponse> entries) {
        ObjectNode result = AUDIT_JSON.createObjectNode();
        result.put("format", "voucher_audit_v1");
        result.put("resource", VoucherAuditFieldCatalog.TEMPLATE);
        result.put("exists", template != null);
        ObjectNode fields = result.putObject("fields");
        if (template == null) return result;
        result.put("templateId", Long.toString(template.templateId));
        if (template.creatorUserId == null) result.putNull("creatorUserId");
        else result.put("creatorUserId", Long.toString(template.creatorUserId));
        ObjectNode header = fields.putObject(VoucherAuditFieldCatalog.TEMPLATE);
        header.put("year", template.year);
        header.put("versionCode", template.versionCode);
        header.put("templateName", template.templateName);
        header.put("enabled", template.enabled);
        header.put("archived", template.archived);
        ObjectNode lines = fields.putObject(VoucherAuditFieldCatalog.TEMPLATE_LINE);
        if (entries == null) {
            for (String field : VoucherAuditFieldCatalog.fields(VoucherAuditFieldCatalog.TEMPLATE_LINE)) lines.putNull(field);
            return result;
        }
        var numbers = lines.putArray("lineNo");
        var subjects = lines.putArray("subjectCode");
        var subjectNames = lines.putArray("subjectName");
        var summaries = lines.putArray("summary");
        var directions = lines.putArray("direction");
        var amounts = lines.putArray("amount");
        var auxiliaries = lines.putArray("auxiliaries");
        for (VoucherTemplateEntryResponse entry : entries) {
            numbers.add(entry.lineNo());
            subjects.add(entry.subjectCode());
            subjectNames.add(entry.subjectName());
            summaries.add(entry.summary());
            directions.add(entry.direction());
            if (entry.combinations() != null) {
                ObjectNode amount = amounts.addObject();
                if (entry.amount() == null) amount.putNull("lineAmount");
                else amount.put("lineAmount", entry.amount().toPlainString());
                var allocated = amount.putArray("allocations");
                var groups = auxiliaries.addArray();
                for (var combination : entry.combinations()) {
                    allocated.addObject().put("debit", combination.debit()).put("credit", combination.credit());
                    groups.add(AUDIT_JSON.valueToTree(combination.items()));
                }
                continue;
            }
            if (entry.amount() == null) amounts.addNull(); else amounts.add(entry.amount().toPlainString());
            if (entry.auxiliaries() == null) auxiliaries.addNull();
            else {
                var values = auxiliaries.addArray();
                for (VoucherEntryAuxiliaryResponse item : entry.auxiliaries()) {
                    ObjectNode value = values.addObject();
                    value.put("dimCode", item.dimCode());
                    value.put("dimName", item.dimName());
                    value.put("valueCode", item.valueCode());
                    value.put("valueName", item.valueName());
                }
            }
        }
        return result;
    }

    private static void retainChangedAuditFields(ObjectNode before, ObjectNode after) {
        retainChangedAuditFields(before, after, false);
    }

    private static void retainChangedAuditFields(ObjectNode before, ObjectNode after, boolean preserveReversalAllocation) {
        ObjectNode left = (ObjectNode) before.get("fields");
        ObjectNode right = (ObjectNode) after.get("fields");
        for (String resource : List.of(VoucherAuditFieldCatalog.VOUCHER, VoucherAuditFieldCatalog.ENTRY,
            VoucherAuditFieldCatalog.TEMPLATE, VoucherAuditFieldCatalog.TEMPLATE_LINE)) {
            ObjectNode a = left.has(resource) ? (ObjectNode) left.get(resource) : null;
            ObjectNode b = right.has(resource) ? (ObjectNode) right.get(resource) : null;
            if (a == null || b == null) continue;
            for (String field : VoucherAuditFieldCatalog.fields(resource)) {
                boolean preserveField = (VoucherAuditFieldCatalog.VOUCHER.equals(resource) && "businessNo".equals(field))
                    || (preserveReversalAllocation && VoucherAuditFieldCatalog.ENTRY.equals(resource)
                        && ("auxiliaries".equals(field) || "debitAmount".equals(field) || "creditAmount".equals(field)));
                if (!preserveField && a.has(field) && b.has(field) && Objects.equals(a.get(field), b.get(field))) {
                    a.remove(field);
                    b.remove(field);
                } else if ((VoucherAuditFieldCatalog.ENTRY.equals(resource)
                    || VoucherAuditFieldCatalog.TEMPLATE_LINE.equals(resource))
                    && a.path(field).isArray() && b.path(field).isArray()) {
                    ArrayNode leftValues = (ArrayNode) a.path(field);
                    ArrayNode rightValues = (ArrayNode) b.path(field);
                    ArrayNode changedBefore = AUDIT_JSON.createArrayNode();
                    ArrayNode changedAfter = AUDIT_JSON.createArrayNode();
                    for (int index = 0; index < Math.max(leftValues.size(), rightValues.size()); index++) {
                        JsonNode oldValue = leftValues.get(index), newValue = rightValues.get(index);
                        if (preserveField || !Objects.equals(oldValue, newValue)) {
                            appendChangedLine(changedBefore, index, oldValue);
                            appendChangedLine(changedAfter, index, newValue);
                        }
                    }
                    a.set(field, changedBefore);
                    b.set(field, changedAfter);
                }
            }
        }
    }

    private static void appendChangedLine(ArrayNode result, int index, JsonNode value) {
        ObjectNode line = result.addObject();
        line.put("ordinal", index + 1);
        line.put("present", value != null);
        if (value != null) line.set("value", value);
    }

    private VoucherCoreRow.EntryTemplate requirePersistedTemplate(VoucherBusinessScope scope,
        VoucherCoreRow.EntryTemplate expected) {
        VoucherCoreRow.EntryTemplate actual = voucherCoreMapper.findEntryTemplateRow(scope, expected.templateId)
            .orElseThrow(() -> new IllegalStateException("凭证模板写入后不存在"));
        if (!Objects.equals(expected.templateId, actual.templateId) || !Objects.equals(expected.year, actual.year)
            || !Objects.equals(expected.versionCode, actual.versionCode)
            || !Objects.equals(expected.templateName, actual.templateName)
            || !Objects.equals(expected.createdBy, actual.createdBy) || !Objects.equals(expected.creatorUserId, actual.creatorUserId) || !Objects.equals(expected.createdAt, actual.createdAt)
            || !Objects.equals(expected.updatedAt, actual.updatedAt)
            || !Objects.equals(expected.entriesIsNull, actual.entriesIsNull)
            || !Objects.equals(expected.enabled, actual.enabled) || !Objects.equals(expected.archived, actual.archived)) {
            throw new IllegalStateException("凭证模板写入后事实与目标不一致");
        }
        return actual;
    }

    private static boolean sameTemplateEntries(List<VoucherTemplateEntryResponse> left,
        List<VoucherTemplateEntryResponse> right) {
        if (left == null || right == null) return left == right;
        if (left.size() != right.size()) return false;
        for (int i = 0; i < left.size(); i++) {
            var a = left.get(i);
            var b = right.get(i);
            if (a.lineNo() != b.lineNo() || !Objects.equals(a.subjectCode(), b.subjectCode())
                || !Objects.equals(a.subjectName(), b.subjectName()) || !Objects.equals(a.summary(), b.summary())
                || !Objects.equals(a.direction(), b.direction()) || !sameAmount(a.amount(), b.amount())
                || !Objects.equals(a.auxiliaries(), b.auxiliaries())) return false;
        }
        return true;
    }

    private enum VoucherAuditOperation {
        CREATE("CREATE", "VOUCHER", "新增凭证", VoucherBusinessScope.AuditWriteKind.INSERT_VOUCHER),
        IMPORT("CREATE", "VOUCHER", "导入凭证", VoucherBusinessScope.AuditWriteKind.INSERT_VOUCHER),
        UPDATE("UPDATE", "VOUCHER", "修改凭证", VoucherBusinessScope.AuditWriteKind.UPDATE_VOUCHER),
        REVIEW("STATUS", "VOUCHER", "复核凭证", VoucherBusinessScope.AuditWriteKind.UPDATE_VOUCHER),
        SUBMIT("STATUS", "VOUCHER", "提交复核", VoucherBusinessScope.AuditWriteKind.UPDATE_VOUCHER),
        RETURN("STATUS", "VOUCHER", "退回凭证", VoucherBusinessScope.AuditWriteKind.UPDATE_VOUCHER),
        CANCEL_REVIEW("STATUS", "VOUCHER", "取消凭证复核", VoucherBusinessScope.AuditWriteKind.UPDATE_VOUCHER),
        POST("POST", "VOUCHER", "记账", VoucherBusinessScope.AuditWriteKind.UPDATE_VOUCHER),
        VOID("STATUS", "VOUCHER", "作废凭证", VoucherBusinessScope.AuditWriteKind.UPDATE_VOUCHER),
        RESTORE("STATUS", "VOUCHER", "恢复作废凭证", VoucherBusinessScope.AuditWriteKind.UPDATE_VOUCHER),
        RED_REVERSAL("CREATE", "VOUCHER", "红字冲销", VoucherBusinessScope.AuditWriteKind.INSERT_VOUCHER),
        TEMPLATE_CREATE("CREATE", "VOUCHER_TEMPLATE", "保存凭证模板", VoucherBusinessScope.AuditWriteKind.INSERT_TEMPLATE),
        TEMPLATE_EDIT("UPDATE", "VOUCHER_TEMPLATE", "编辑凭证模板", VoucherBusinessScope.AuditWriteKind.UPDATE_TEMPLATE),
        TEMPLATE_DELETE("DELETE", "VOUCHER_TEMPLATE", "删除凭证模板", VoucherBusinessScope.AuditWriteKind.UPDATE_TEMPLATE);
        private final String action, target, summary;
        private final VoucherBusinessScope.AuditWriteKind write;
        VoucherAuditOperation(String action, String target, String summary, VoucherBusinessScope.AuditWriteKind write) {
            this.action = action;
            this.target = target;
            this.summary = summary;
            this.write = write;
        }
        private boolean createsDraft() { return this == CREATE || this == IMPORT; }

        private boolean allows(VoucherBusinessAction action) {
            return switch (this) {
                case CREATE -> action == VoucherBusinessAction.VOUCHER_CREATE;
                case IMPORT -> action == VoucherBusinessAction.VOUCHER_IMPORT;
                case UPDATE -> action == VoucherBusinessAction.VOUCHER_EDIT;
                case REVIEW, RETURN, CANCEL_REVIEW -> action == VoucherBusinessAction.VOUCHER_REVIEW;
                case SUBMIT -> action == VoucherBusinessAction.VOUCHER_SUBMIT;
                case POST -> action == VoucherBusinessAction.VOUCHER_POST;
                case VOID -> action == VoucherBusinessAction.VOUCHER_VOID;
                case RESTORE -> action == VoucherBusinessAction.VOUCHER_RESTORE;
                case RED_REVERSAL -> action == VoucherBusinessAction.VOUCHER_CREATE;
                case TEMPLATE_CREATE, TEMPLATE_EDIT -> action == VoucherBusinessAction.ENTRY_TEMPLATE_MANAGE;
                case TEMPLATE_DELETE -> action == VoucherBusinessAction.ENTRY_TEMPLATE_ARCHIVE;
            };
        }
    }

    /** 仅由本服务的真实凭证或手工模板写入及回读签发。 */
    public static final class VoucherAuditIntent {
        private final VoucherBusinessScope scope;
        private final VoucherAuditOperation operation;
        private final long writtenId;
        private final long eventTargetId;
        private final String before, after, occurredAt;
        private final AuditEventIdentity sourceIdentity;
        private VoucherAuditIntent(VoucherBusinessScope scope, VoucherAuditOperation operation, long targetId,
            String before, String after) {
            this(scope, operation, targetId, targetId, before, after, null);
        }
        private VoucherAuditIntent(VoucherBusinessScope scope, VoucherAuditOperation operation, long writtenId,
            long eventTargetId, String before, String after, AuditEventIdentity sourceIdentity) {
            if (scope == null || operation == null || writtenId <= 0 || eventTargetId <= 0
                || operation != VoucherAuditOperation.RED_REVERSAL && writtenId != eventTargetId
                || operation == VoucherAuditOperation.RED_REVERSAL && writtenId == eventTargetId
                || before == null || after == null) {
                throw new IllegalArgumentException("凭证审计真实事实不完整");
            }
            this.scope = scope;
            this.operation = operation;
            this.writtenId = writtenId;
            this.eventTargetId = eventTargetId;
            this.before = before;
            this.after = after;
            this.occurredAt = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
            this.sourceIdentity = sourceIdentity;
        }
        public boolean isFor(VoucherBusinessScope candidate, List<VoucherBusinessScope.AuditWrite> writes) {
            String templateNamespace = templateSourceNamespace();
            return scope == candidate && operation.allows(candidate.getAuditAction())
                && writes.equals(List.of(new VoucherBusinessScope.AuditWrite(operation.write, writtenId)))
                && (templateNamespace == null || sourceIdentity != null
                    && templateNamespace.equals(sourceIdentity.sourceNamespace())
                    && Long.toString(writtenId).equals(sourceIdentity.eventKey())
                    && (operation == VoucherAuditOperation.TEMPLATE_EDIT
                        ? sourceIdentity.subEventKey() != null && sourceIdentity.subEventKey().matches("[1-9][0-9]{0,18}")
                        : sourceIdentity.subEventKey() == null));
        }
        public boolean requiresUnusedTemplateSource() { return templateSourceNamespace() != null; }

        private String templateSourceNamespace() {
            return switch (operation) {
                case TEMPLATE_CREATE -> ENTRY_TEMPLATE_CREATED_SOURCE;
                case TEMPLATE_EDIT -> ENTRY_TEMPLATE_EDITED_SOURCE;
                case TEMPLATE_DELETE -> ENTRY_TEMPLATE_ARCHIVED_SOURCE;
                default -> null;
            };
        }
        public boolean matchesRow(com.fms.audit.TenantAuditEventRow row) {
            return row != null && "07".equals(row.moduleCode()) && actionType().equals(row.actionType())
                && targetType().equals(row.targetType()) && targetId().equals(row.targetCode())
                && summary().equals(row.changeSummary()) && before.equals(row.beforeSnapshot())
                && after.equals(row.afterSnapshot()) && occurredAt.equals(row.occurredAtIso());
        }
        public String actionType() { return operation.action; }
        public String targetType() { return operation.target; }
        public String targetId() { return Long.toString(eventTargetId); }
        public String summary() { return operation.summary; }
        public String beforeSnapshot() { return before; }
        public String afterSnapshot() { return after; }
        public String occurredAtIso() { return occurredAt; }
        public AuditEventIdentity sourceIdentity() { return sourceIdentity; }
        @Override public String toString() { return "凭证审计来源事实（不回显）"; }
    }

    private static AuditEventIdentity issuedVoucherAuditIdentity(String namespace, String writtenBusinessNo) {
        return new AuditEventIdentity(namespace, requireIssuedVoucherBusinessNo(writtenBusinessNo), null);
    }

    private static String requireIssuedVoucherBusinessNo(String writtenBusinessNo) {
        if (writtenBusinessNo == null || writtenBusinessNo.isBlank() || writtenBusinessNo.length() > 64
            || !StandardCharsets.US_ASCII.newEncoder().canEncode(writtenBusinessNo)) {
            throw new IllegalStateException("凭证的永久业务编号不可核");
        }
        return writtenBusinessNo;
    }

    /** 仅凭证服务在目标锁及实际行读取后签发的稳定创建人证明。 */
    public static final class VoucherOwnerProof {
        private final BusinessWriteRoute route;
        private final VoucherBusinessScope sourceScope;
        private final VoucherBusinessAction action;
        private final long targetId;
        private final Long creatorUserId;
        private final boolean template;
        private VoucherOwnerProof(BusinessWriteRoute route, VoucherBusinessScope sourceScope,
            VoucherBusinessAction action, long targetId, Long creatorUserId, boolean template) {
            if ((route == null) == (sourceScope == null) || action == null || targetId <= 0
                || creatorUserId != null && creatorUserId <= 0) {
                throw new IllegalArgumentException("凭证目标创建人事实不可核");
            }
            this.route = route;
            this.sourceScope = sourceScope;
            this.action = action;
            this.targetId = targetId;
            this.creatorUserId = creatorUserId;
            this.template = template;
        }
        public boolean isFor(VoucherBusinessScope candidate) {
            return candidate != null && candidate.matchesOwnerScope(route, sourceScope, action);
        }
        public long targetId() { return targetId; }
        public Long creatorUserId() { return creatorUserId; }
        public boolean template() { return template; }
        @Override public String toString() { return "凭证锁内归属事实（不回显）"; }
    }

    /** 仅定时任务凭证已写入并完整回读后签发，不能由调用方传入裸编号代替。 */
    public static final class ScheduledVoucherAuditIntent {
        private final ScheduledTaskScope task;
        private final Thread owner = Thread.currentThread();
        private final long voucherId;
        private final String internalNo;
        private final String beforeSnapshot;
        private final String afterSnapshot;
        private final AuditEventIdentity sourceIdentity;
        private boolean consumed;

        private ScheduledVoucherAuditIntent(ScheduledTaskScope task, VoucherBusinessScope scope, VoucherRecord actual) {
            if (task == null || actual == null || actual.voucherId() <= 0
                || actual.internalNo() == null || actual.internalNo().isBlank()
                || !task.getTenantCode().equals(actual.tenantCode())
                || task.getPeriod().getYear() != actual.year() || task.getPeriod().getMonthValue() != actual.month()) {
                throw new IllegalArgumentException("定时任务凭证来源事实无效");
            }
            task.checkCurrentAction();
            this.task = task;
            this.voucherId = actual.voucherId();
            this.internalNo = actual.internalNo();
            ObjectNode before = voucherAuditSnapshot(null, null, true);
            ObjectNode after = voucherAuditSnapshot(actual, null, true);
            retainChangedAuditFields(before, after);
            this.beforeSnapshot = before.toString();
            this.afterSnapshot = after.toString();
            String namespace = switch (task.getTaskKind()) {
                case ASSET_DEPRECIATION -> "asset.depreciation.voucher-creation.v1";
                case FUND_AUTO_VOUCHER -> "fund.automation.voucher-creation.v1";
                case ACCOUNTING_PERIOD_BACKFILL -> throw new TenantLifecycleFenceException("会计期间补期任务不能制证");
            };
            this.sourceIdentity = issuedVoucherAuditIdentity(namespace, actual.businessNo());
            scope.claimScheduledVoucherNumber(task, voucherId, sourceIdentity.eventKey());
        }

        public long voucherId(ScheduledTaskScope candidate) { require(candidate); return voucherId; }
        public String internalNo(ScheduledTaskScope candidate) { require(candidate); return internalNo; }
        public String beforeSnapshot(ScheduledTaskScope candidate) { require(candidate); return beforeSnapshot; }
        public String afterSnapshot(ScheduledTaskScope candidate) { require(candidate); return afterSnapshot; }
        public AuditEventIdentity sourceIdentity(ScheduledTaskScope candidate) { require(candidate); return sourceIdentity; }
        public void consume(ScheduledTaskScope candidate) { require(candidate); consumed = true; }
        private void require(ScheduledTaskScope candidate) {
            if (candidate != task || Thread.currentThread() != owner || consumed) {
                throw new IllegalStateException("定时任务凭证来源证明已失效");
            }
            task.checkCurrentAction();
        }
        @Override public String toString() { return "定时任务凭证来源事实（不回显）"; }
    }

    /** 仅由外部凭证固定写入、目标锁与写后回读共同形成。 */
    public static final class ExternalVoucherAuditIntent {
        private final ExternalVoucherWriteScope scope;
        private final VoucherWriteTarget target;
        private final TenantExternalVoucherAuditWriter.Operation operation;
        private final VoucherResponse before;
        private final VoucherResponse after;
        private final String beforeSnapshot;
        private final String afterSnapshot;
        private final AuditEventIdentity sourceIdentity;
        private ExternalVoucherAuditIntent(ExternalVoucherWriteScope scope, VoucherWriteTarget target,
            TenantExternalVoucherAuditWriter.Operation operation, VoucherRecord before, Long beforeCreator,
            VoucherRecord after, Long afterCreator) {
            this(scope, target, operation, before, beforeCreator, after, afterCreator, null);
        }

        private ExternalVoucherAuditIntent(ExternalVoucherWriteScope scope, VoucherWriteTarget target,
            TenantExternalVoucherAuditWriter.Operation operation, VoucherRecord before, Long beforeCreator,
            VoucherRecord after, Long afterCreator, VoucherLinkStatusChange link) {
            if (scope == null || target == null || operation == null || after == null || after.voucherId() <= 0
                || !Objects.equals(scope.getTenantCode(), target.tenantCode())
                || !Objects.equals(target.tenantCode(), after.tenantCode())) {
                throw new IllegalArgumentException("外部凭证审计目标不一致");
            }
            Long expected = target.expectedVoucherId();
            boolean matches = switch (operation) {
                case CREATE -> before == null && expected == null;
                case CREATE_DRAFT -> before == null && expected != null && expected > 0
                    && expected.longValue() != after.voucherId();
                case UPDATE, VOID -> before != null && expected != null && expected == before.voucherId()
                    && before.voucherId() == after.voucherId();
                case RED_REVERSAL -> before != null && expected != null && expected == before.voucherId()
                    && before.voucherId() != after.voucherId();
            };
            if (!matches || before != null && !Objects.equals(before.tenantCode(), after.tenantCode())) {
                throw new IllegalArgumentException("外部凭证审计动作与实际写入不一致");
            }
            if (before != null && before.voucherId() == after.voucherId()
                && !Objects.equals(beforeCreator, afterCreator)) {
                throw new IllegalStateException("外部凭证制单主体在写入期间发生变化");
            }
            this.scope = scope;
            this.target = target;
            this.operation = operation;
            this.before = before == null ? null : before.toResponse();
            this.after = after.toResponse();
            boolean detail = operation != TenantExternalVoucherAuditWriter.Operation.VOID;
            ObjectNode left = voucherAuditSnapshot(before, beforeCreator, detail);
            ObjectNode right = voucherAuditSnapshot(after, afterCreator, detail);
            retainChangedAuditFields(left, right, operation == TenantExternalVoucherAuditWriter.Operation.RED_REVERSAL);
            recordVoucherLinkStatus(left, right, after.voucherId(), link);
            this.beforeSnapshot = left.toString();
            this.afterSnapshot = right.toString();
            String namespace = switch (operation) {
                case CREATE, CREATE_DRAFT -> "voucher.external.creation.v1";
                case RED_REVERSAL -> "voucher.external.red-reversal.v1";
                case UPDATE, VOID -> null;
            };
            this.sourceIdentity = namespace == null ? null : issuedVoucherAuditIdentity(namespace, after.businessNo());
        }
        public boolean isFor(ExternalVoucherWriteScope candidate, VoucherWriteTarget supplied) {
            return scope == candidate && target == supplied;
        }
        public TenantExternalVoucherAuditWriter.Operation operation() { return operation; }
        public VoucherResponse before() { return before; }
        public VoucherResponse after() { return after; }
        public String beforeSnapshot() { return beforeSnapshot; }
        public String afterSnapshot() { return afterSnapshot; }
        public AuditEventIdentity sourceIdentity() { return sourceIdentity; }
        @Override public String toString() { return "外部凭证审计来源事实（不回显）"; }
    }

    private void requireExternalWriteDependencies(VoucherWriteTarget target) {
        if (target == null || tenantTableRouteService == null || voucherCoreMapper == null
            || externalVoucherAuditWriter == null || voucherSessions == null) {
            throw new TenantLifecycleFenceException("外部凭证固定写入或同事务审计依赖未初始化");
        }
        externalVoucherAuditWriter.requireSourceSession(voucherSessions);
        target.requireCurrent();
    }

    private static long requireExpectedVoucherId(VoucherWriteTarget target) {
        Long voucherId = target == null ? null : target.expectedVoucherId();
        if (voucherId == null || voucherId <= 0) {
            throw new TenantLifecycleFenceException("凭证写入目标没有已核实的当前凭证关联");
        }
        return voucherId;
    }

    private VoucherRecord externalVoucherForWrite(ExternalVoucherWriteScope scope, long voucherId) {
        scope.requireAuditSession(voucherSessions);
        if (!voucherCoreMapper.lockVoucherRow(scope, voucherId)) {
            throw new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND);
        }
        VoucherCoreRow.Voucher row = voucherCoreMapper.findVoucherRow(scope, voucherId)
            .orElseThrow(() -> new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND));
        VoucherRecord record = fixedTableRecord(scope, row);
        if (!scope.getTenantCode().equals(record.tenantCode())) {
            throw new BusinessException(2402, "凭证不属于当前企业", HttpStatus.FORBIDDEN);
        }
        return record;
    }

    private VoucherRecord voucherForTenant(long voucherId, String tenantCode) {
        VoucherRecord record = voucherRepository.find(voucherId)
            .orElseThrow(() -> new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND));
        if (!record.tenantCode().equals(tenantCode)) {
            throw new BusinessException(2402, "凭证不属于当前企业", HttpStatus.FORBIDDEN);
        }
        return record;
    }

    /** 凭证写入口先取得排他生命周期锁，再重读凭证及企业归属。 */
    private VoucherWriteContext voucherForWrite(long voucherId, VoucherBusinessAction action) {
        if (tenantTableRouteService == null) {
            VoucherRecord beforeLock = voucher(voucherId);
            lifecycleWriteGuard.lockForExclusiveEnabledTenant(beforeLock.tenantCode());
            VoucherRecord current = voucher(voucherId);
            if (!beforeLock.tenantCode().equals(current.tenantCode())) {
                throw new BusinessException(2402, "凭证租户在锁定期间发生变化", HttpStatus.FORBIDDEN);
            }
            ensureCurrentTenant(current.tenantCode());
            return new VoucherWriteContext(current, null, null, null, null, null);
        }
        return voucherForWrite(tenantTableRouteService.currentExclusiveWrite(), voucherId, action);
    }

    private VoucherWriteContext voucherForWrite(BusinessWriteRoute route, long voucherId, VoucherBusinessAction action) {
        try (VoucherBusinessScope scope = tenantTableRouteService.currentVoucherBusiness(route, action)) {
            scope.requireSourceSession(voucherSessions);
            if (!voucherCoreMapper.lockVoucherRow(scope, voucherId)) {
                throw new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND);
            }
            VoucherCoreRow.Voucher row = voucherCoreMapper.findVoucherRow(scope, voucherId)
                .orElseThrow(() -> new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND));
            var proof = new VoucherOwnerProof(route, null, action, row.voucherId, row.creatorUserId, false);
            scope.requireTargetOwner(proof);
            VoucherRecord current = fixedTableRecord(scope, row);
            ensureCurrentTenant(current.tenantCode());
            return new VoucherWriteContext(current, route, proof, row.draftRevision, row.manualOriginVerified, row.periodId);
        }
    }

    private VoucherRecord voucherForExternalWrite(long voucherId, String tenantCode) {
        VoucherRecord beforeLock = voucherForTenant(voucherId, tenantCode);
        lifecycleWriteGuard.lockForEnabledTenant(beforeLock.tenantCode());
        VoucherRecord current = voucherRepository.find(voucherId)
            .orElseThrow(() -> new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND));
        if (!tenantCode.equals(current.tenantCode()) || !beforeLock.tenantCode().equals(current.tenantCode())) {
            throw new BusinessException(2402, "凭证不属于当前企业", HttpStatus.FORBIDDEN);
        }
        return current;
    }

    /** Batch calls are self-invocations, so the outer transaction and tenant lock
     * are established here before any item is read or delegated. */
    private void lockBatchTenant(VoucherBatchRequest request, VoucherBusinessAction action) {
        String tenantCode = currentTenantCode();
        if (tenantTableRouteService == null) {
            lifecycleWriteGuard.lockForExclusiveEnabledTenant(tenantCode);
            for (Long voucherId : request.voucherIds()) {
                if (!tenantCode.equals(voucher(voucherId).tenantCode())) {
                    throw new BusinessException(2402, "凭证不属于当前企业", HttpStatus.FORBIDDEN);
                }
            }
            return;
        }
        BusinessWriteRoute route = tenantTableRouteService.currentExclusiveWrite();
        if (!Objects.equals(tenantCode, route.getTenantCode())) {
            throw new BusinessException(2402, "凭证不属于当前企业", HttpStatus.FORBIDDEN);
        }
        for (Long voucherId : request.voucherIds()) {
            try (VoucherBusinessScope scope = tenantTableRouteService.currentVoucherBusiness(route, action)) {
                scope.requireSourceSession(voucherSessions);
                if (!voucherCoreMapper.lockVoucherRow(scope, voucherId)) {
                    throw new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND);
                }
                VoucherCoreRow.Voucher row = voucherCoreMapper.findVoucherRow(scope, voucherId)
                    .orElseThrow(() -> new BusinessException(2401, "凭证不存在", HttpStatus.NOT_FOUND));
                scope.requireTargetOwner(new VoucherOwnerProof(route, null, action, row.voucherId,
                    row.creatorUserId, false));
            }
        }
    }

    private void ensureCurrentTenant(String tenantCode) {
        String currentTenantCode = currentTenantCode();
        if (!currentTenantCode.equals(tenantCode)) {
            throw new BusinessException(2402, "凭证不属于当前企业", HttpStatus.FORBIDDEN);
        }
    }

    private void requireRequestedTenant(String requestedTenant, String scopedTenant) {
        if (!Objects.equals(requestedTenant, scopedTenant)) {
            throw new BusinessException(2402, "凭证不属于当前企业", HttpStatus.FORBIDDEN);
        }
    }

    private String currentTenantCode() {
        return permissionService.currentPrincipal().tenantCode();
    }

    private boolean allowSameAuditor(String tenantCode) {
        Object value = tenantService.systemParameterOrDefault(tenantCode, "ALLOW_SAME_AUDITOR", null);
        if (value instanceof Integer number && (number == 0 || number == 1)) return number == 1;
        if (value instanceof Long number && (number == 0L || number == 1L)) return number == 1L;
        if (value instanceof java.math.BigInteger number
            && (java.math.BigInteger.ZERO.equals(number) || java.math.BigInteger.ONE.equals(number))) {
            return java.math.BigInteger.ONE.equals(number);
        }
        throw new IllegalStateException("制单复核职责分离参数不可核");
    }

    public boolean allowSameAuditorForOwnNotice(com.fms.notice.NoticeCurrentProjection.Scope owner) {
        if (owner == null || owner.getUserId() != permissionService.currentPrincipal().userId()) {
            throw new TenantLifecycleFenceException("本人通知的制单复核来源不可核");
        }
        return allowSameAuditor(owner.getTenantCode());
    }

    public boolean allowSameAuditorForPendingReviewNotice(TenantTableRouteService.NoticeInternalWriteScope scope,
            com.fms.notice.NoticeDeliveryService.Claim claim) {
        com.fms.notice.NoticeDeliveryService.Claim.requirePendingVoucherSource(claim, scope);
        return allowSameAuditor(scope.getTenantCode());
    }

    private boolean isCrossTenantReviewSession() {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        return principal != null
            && principal.isCrossTenant()
            && principal.permissions() != null
            && principal.permissions().contains("voucher:review");
    }

    private void ensureCrossTenantReviewStatus(VoucherRecord current, String action) {
        ensureCrossTenantReviewStatus(current.status(), action);
    }

    private void ensureCrossTenantReviewStatus(String status, String action) {
        if (isCrossTenantReviewSession() && !"待复核".equals(status)) {
            throw new BusinessException(
                2417,
                "跨企业复核会话仅可" + action + "待复核凭证",
                HttpStatus.FORBIDDEN
            );
        }
    }

    private void validateDraftEditDate(VoucherRecord current, VoucherCreateRequest request, boolean manualChange) {
        if (manualChange) {
            requireOrdinaryVoucherStorageDate(request.voucherDate());
        }
        validateVoucherDate(request);
        if (manualChange && request.year() != current.year()) {
            throw new BusinessException(2403, "编辑日期须在原会计年度内，跨年请使用复制为新凭证", HttpStatus.BAD_REQUEST);
        }
    }

    private static void requireOrdinaryVoucherStorageDate(LocalDate voucherDate) {
        if (voucherDate == null || !VoucherPeriodInput.isDatedYear(voucherDate.getYear())) {
            throw new BusinessException(2403, "凭证日期须在1000-01-01至9999-12-31之间", HttpStatus.BAD_REQUEST);
        }
    }

    private void validateVoucherDate(VoucherCreateRequest request) {
        YearMonth period = YearMonth.of(request.year(), request.month());
        if (request.voucherDate().isBefore(period.atDay(1)) || request.voucherDate().isAfter(period.atEndOfMonth())) {
            throw new BusinessException(2403, "凭证日期必须在所属会计期间内", HttpStatus.BAD_REQUEST);
        }
    }

    private void requireManualVoucherDate(VoucherBusinessScope scope, LocalDate voucherDate) {
        requireVoucherDateWithinBusinessWindow(voucherDate, LocalDate.now(BUSINESS_ZONE),
            voucherCoreMapper.findLatestClosedPeriodEnd(scope), "手工");
    }

    private static void requireVoucherDateWithinBusinessWindow(LocalDate voucherDate, LocalDate businessDate,
        LocalDate latestClosedEnd, String voucherKind) {
        if (voucherDate.isAfter(businessDate)) {
            throw new BusinessException(2403, voucherKind + "凭证日期不能晚于当前业务日期", HttpStatus.BAD_REQUEST);
        }
        if (latestClosedEnd != null && !voucherDate.isAfter(latestClosedEnd)) {
            throw new BusinessException(2403, voucherKind + "凭证日期须晚于最近已结账期间末日", HttpStatus.BAD_REQUEST);
        }
    }

    private void validateRequestPeriod(VoucherCreateRequest request) {
        YearMonth.of(request.year(), request.month());
    }

    private void validateEntryCount(List<VoucherEntryRequest> entries) {
        if (entries == null || entries.size() < 2) {
            throw new BusinessException(2404, "凭证至少需要两条分录", HttpStatus.BAD_REQUEST);
        }
    }

    private void requireManualVoucherLineLimit(VoucherCreateRequest request) {
        Object value = tenantService.systemParameterOrDefault(request.tenantCode(), "MAX_VOUCHER_LINE", null);
        if (!(value instanceof String limit) || !limit.matches("[1-9][0-9]*") || "1".equals(limit)) {
            throw new TenantLifecycleFenceException("企业凭证分录行数上限缺失或无效");
        }
        String entryCount = Integer.toString(request.entries().size());
        if (entryCount.length() > limit.length()
            || (entryCount.length() == limit.length() && entryCount.compareTo(limit) > 0)) {
            throw new BusinessException(2404, "凭证分录数超过本企业设置的上限 " + limit, HttpStatus.BAD_REQUEST);
        }
    }

    private String resolveVersionCode(VoucherCreateRequest request) {
        String versionCode = request.versionCode() != null && !request.versionCode().isBlank()
            ? request.versionCode().trim()
            : subjectService.tree(request.tenantCode(), request.year()).versionCode();
        subjectService.requireEnabledVersionForBusinessWrite(request.tenantCode(), request.year(), versionCode);
        return versionCode;
    }

    private String resolveVersionCode(VoucherCreateRequest request, TrustedBusinessYearContext year) {
        String requested = request.versionCode() == null ? "" : request.versionCode().trim();
        if (!requested.isBlank() && !Objects.equals(requested, year.getVersionCode())) {
            throw new BusinessException(2425, "新凭证必须使用当前年度科目版本", HttpStatus.BAD_REQUEST);
        }
        return year.getVersionCode();
    }

    private String resolveVersionCode(VoucherCreateRequest request, AccountingBusinessReadScope year) {
        String requested = request.versionCode() == null ? "" : request.versionCode().trim();
        if (!requested.isBlank() && !Objects.equals(requested, year.getVersionCode())) {
            throw new BusinessException(2425, "新凭证必须使用当前年度科目版本", HttpStatus.BAD_REQUEST);
        }
        return year.getVersionCode();
    }

    private String resolveDraftValidationVersion(VoucherCreateRequest request) {
        String versionCode = subjectService.tree(request.tenantCode(), request.year()).versionCode();
        subjectService.requireEnabledVersionForBusinessWrite(request.tenantCode(), request.year(), versionCode);
        return versionCode;
    }

    private String resolveDraftValidationVersion(VoucherCreateRequest request, TrustedBusinessYearContext year) {
        return year.getVersionCode();
    }

    private String resolveDraftValidationVersion(AccountingBusinessReadScope year) {
        return year.getVersionCode();
    }

    private void requireOriginalDraftVersion(VoucherRecord current, VoucherCreateRequest request) {
        if (request.versionCode() != null && !request.versionCode().isBlank()
            && !Objects.equals(current.versionCode(), request.versionCode().trim())) {
            throw new BusinessException(2425, "凭证草稿的来源科目版本不可更改", HttpStatus.BAD_REQUEST);
        }
    }

    private List<VoucherEntryRecord> buildEntries(VoucherCreateRequest request, String versionCode, long voucherId,
        boolean allocateEntryId, boolean markAuxiliaryUsed) {
        return buildEntries(request, versionCode, voucherId, allocateEntryId, markAuxiliaryUsed, null);
    }

    private List<VoucherEntryRecord> buildEntries(VoucherCreateRequest request, String versionCode, long voucherId,
        boolean allocateEntryId, boolean markAuxiliaryUsed, AccountingBusinessReadScope readScope) {
        return buildEntries(request, versionCode, voucherId, allocateEntryId, markAuxiliaryUsed, readScope, false);
    }

    private List<VoucherEntryRecord> buildEntries(VoucherCreateRequest request, String versionCode, long voucherId,
        boolean allocateEntryId, boolean markAuxiliaryUsed, AccountingBusinessReadScope readScope, boolean preserveAmounts) {
        return java.util.stream.IntStream.range(0, request.entries().size())
            .mapToObj(index -> buildEntry(request, versionCode, voucherId, allocateEntryId, markAuxiliaryUsed,
                readScope, index, preserveAmounts))
            .toList();
    }

    private static void requireManualDraftAmountPrecision(List<VoucherEntryRecord> original, List<VoucherEntryRequest> requested) {
        int originalCount = original == null ? 0 : original.size();
        for (int index = 0; index < Math.max(originalCount, requested.size()); index++) {
            VoucherEntryRecord previous = index < originalCount ? original.get(index) : null;
            VoucherEntryRequest next = index < requested.size() ? requested.get(index) : null;
            if (next != null && (exceedsDraftEntryCapacity(next.debitAmount()) || exceedsDraftEntryCapacity(next.creditAmount()))) {
                throw new BusinessException(2405, "第 " + (index + 1) + " 条分录金额超出可保存范围", HttpStatus.BAD_REQUEST);
            }
            boolean previousHasExtraPrecision = previous != null
                && (hasSubCentAmount(previous.debitAmount()) || hasSubCentAmount(previous.creditAmount()));
            if (previousHasExtraPrecision) {
                if (next == null || !Objects.equals(previous.subjectCode(), next.subjectCode())
                    || !sameAmount(previous.debitAmount(), next.debitAmount())
                    || !sameAmount(previous.creditAmount(), next.creditAmount())) {
                    throw new BusinessException(2405, "第 " + (index + 1) + " 条分录须保留原科目和原精确借贷金额",
                        HttpStatus.BAD_REQUEST);
                }
            } else if (next != null && (hasSubCentAmount(next.debitAmount()) || hasSubCentAmount(next.creditAmount()))) {
                throw new BusinessException(2405, "第 " + (index + 1) + " 条分录的新录入金额最多保留两位小数",
                    HttpStatus.BAD_REQUEST);
            }
        }
    }

    private static boolean hasSubCentAmount(BigDecimal value) {
        return value != null && value.stripTrailingZeros().scale() > 2;
    }

    private static boolean exceedsDraftEntryCapacity(BigDecimal value) {
        return value != null && value.abs().compareTo(MAX_DRAFT_ENTRY_AMOUNT) > 0;
    }

    private VoucherEntryRecord buildEntry(VoucherCreateRequest request, String versionCode, long voucherId,
        boolean allocateEntryId, boolean markAuxiliaryUsed, AccountingBusinessReadScope readScope, int index,
        boolean preserveAmounts) {
        VoucherEntryRequest entry = request.entries().get(index);
        BigDecimal debit = preserveAmounts ? entry.debitAmount() : money(entry.debitAmount());
        BigDecimal credit = preserveAmounts ? entry.creditAmount() : money(entry.creditAmount());
        if (debit == null || credit == null) {
            throw new BusinessException(2405, "凭证分录须提供明确的借贷金额", HttpStatus.BAD_REQUEST);
        }
        if (debit.signum() < 0 || credit.signum() < 0) {
            throw new BusinessException(2405, "分录金额不能为负数", HttpStatus.BAD_REQUEST);
        }
        if (debit.signum() > 0 && credit.signum() > 0) {
            throw new BusinessException(2405, "同一分录不能同时填写借方和贷方金额", HttpStatus.BAD_REQUEST);
        }
        if (debit.signum() == 0 && credit.signum() == 0) {
            throw new BusinessException(2405, "分录借方或贷方金额必须填写一项", HttpStatus.BAD_REQUEST);
        }
        AccountingSubjectResponse subject = readScope == null
            ? subjectService.find(request.tenantCode(), request.year(), versionCode, entry.subjectCode())
            : subjectService.findBusinessSubject(readScope, entry.subjectCode());
        if (!subject.enabled()) {
            throw new BusinessException(2406, "停用科目不能用于凭证分录：" + subject.subjectCode(), HttpStatus.BAD_REQUEST);
        }
        if (!subject.leaf()) {
            throw new BusinessException(2406, "凭证分录只能选择末级科目：" + subject.subjectCode(), HttpStatus.BAD_REQUEST);
        }
        long entryId = allocateEntryId ? voucherRepository.nextEntryId() : 0;
        var combinations = entry.combinations() == null ? null : voucherAuxiliaries.resolveEntryCombinations(entry, subject, readScope, debit, credit);
        List<VoucherEntryAuxiliaryRecord> auxiliaries = combinations != null ? null
            : readScope == null
                ? resolveAuxiliaries(request.tenantCode(), versionCode, subject.subjectCode(), entry.auxiliaries(), markAuxiliaryUsed)
                : voucherAuxiliaries.resolveBusinessAuxiliaries(subject, entry.auxiliaries(), readScope, debit, credit);
        String cashFlowItemKey = normalizeCashFlowItemKey(
            entry.cashFlowItemKey(), subject.subjectCode(), request.tenantCode(), readScope);
        return new VoucherEntryRecord(
            entryId,
            voucherId,
            index + 1,
            subject.subjectCode(),
            subject.subjectName(),
            resolveEntrySummary(request, entry),
            debit,
            credit,
            auxiliaries,
            cashFlowItemKey,
            entry.sourceLineNo(),
            entry.sourceAggregationKey(),
            entry.sourceRuleEntrySequence(),
            entry.sourceLineNos(),
            combinations
        );
    }

    private static String resolveEntrySummary(VoucherCreateRequest request, VoucherEntryRequest entry) {
        return entry.summary() == null || entry.summary().isBlank() ? request.normalizedSummary() : entry.summary().trim();
    }

    private String normalizeCashFlowItemKey(
        String value, String subjectCode, String tenantCode, AccountingBusinessReadScope readScope
    ) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim();
        boolean exists = readScope == null
            ? cashFlowItemCatalog.contains(tenantCode, normalized)
            : cashFlowItemCatalog.contains(readScope, normalized);
        if (!exists) {
            throw new BusinessException(2419, "现金流量项目不存在：" + normalized, HttpStatus.BAD_REQUEST);
        }
        if (!List.of("1001", "1002", "1012").contains(subjectCode)) {
            throw new BusinessException(2419, "只有现金或银行类科目可以关联现金流量项目", HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    private List<VoucherEntryAuxiliaryRecord> resolveAuxiliaries(
        String tenantCode,
        String versionCode,
        String subjectCode,
        List<VoucherEntryAuxiliaryRequest> selections,
        boolean markUsed
    ) {
        List<AuxiliaryRuleRecord> rules = applicableVoucherRules(tenantCode, versionCode, subjectCode);
        Map<String, AuxiliaryTypeRecord> requiredTypes = new LinkedHashMap<>();
        Map<String, AuxiliaryTypeRecord> allowedTypes = new LinkedHashMap<>();
        for (AuxiliaryRuleRecord rule : rules) {
            for (String dimType : rule.dimTypes()) {
                AuxiliaryTypeRecord type = findAuxiliaryType(tenantCode, dimType);
                allowedTypes.put(type.dimCode(), type);
                if ("必填".equals(rule.required())) {
                    requiredTypes.put(type.dimCode(), type);
                }
            }
        }
        var selectedByDim = VoucherAuxiliaryValidator.auxiliarySelectionsByDimension(selections);
        for (AuxiliaryTypeRecord type : requiredTypes.values()) {
            VoucherEntryAuxiliaryRequest selection = selectedByDim.get(type.dimCode());
            if (selection == null || selection.valueCode() == null || selection.valueCode().isBlank()) {
                throw new BusinessException(2417, subjectCode + " 必须填写辅助核算：" + type.displayName(), HttpStatus.BAD_REQUEST);
            }
        }
        List<VoucherEntryAuxiliaryRecord> resolved = new ArrayList<>();
        for (VoucherEntryAuxiliaryRequest selection : selectedByDim.values()) {
            String dimCode = selection.dimCode().trim();
            AuxiliaryTypeRecord type = allowedTypes.get(dimCode);
            if (type == null) {
                throw new BusinessException(2418, subjectCode + " 不需要填写该辅助核算维度：" + dimCode, HttpStatus.BAD_REQUEST);
            }
            if (selection.valueCode() == null || selection.valueCode().isBlank()) {
                continue;
            }
            AuxiliaryValueRecord value = auxiliaryRepository.findValueByCode(tenantCode, dimCode, selection.valueCode().trim())
                .orElseThrow(() -> new BusinessException(2419, "辅助核算值不存在：" + selection.valueCode(), HttpStatus.BAD_REQUEST));
            if (!value.enabled()) {
                throw new BusinessException(2419, "停用的辅助核算值不能用于凭证：" + value.valueName(), HttpStatus.BAD_REQUEST);
            }
            if (markUsed) {
                markAuxiliaryValueUsed(value, "凭证管理");
            }
            resolved.add(new VoucherEntryAuxiliaryRecord(type.dimCode(), type.displayName(), value.valueCode(), value.valueName()));
        }
        return resolved;
    }

    private List<AuxiliaryRuleRecord> applicableVoucherRules(String tenantCode, String versionCode, String subjectCode) {
        return auxiliaryRepository.findRules(tenantCode).stream()
            .filter(rule -> Objects.equals(versionCode, rule.versionCode()))
            .filter(rule -> "启用".equals(rule.status()))
            .filter(rule -> rule.applicableBusinesses().contains("凭证"))
            .filter(rule -> VoucherAuxiliaryValidator.appliesToSubject(rule.subjectScope(), subjectCode))
            .toList();
    }

    private AuxiliaryTypeRecord findAuxiliaryType(String tenantCode, String dimType) {
        return auxiliaryRepository.findTypes(tenantCode).stream()
            .filter(AuxiliaryTypeRecord::enabled)
            .filter(type -> dimType.equals(type.dimCode()) || dimType.equals(type.dimName()) || dimType.equals(type.displayName()))
            .findFirst()
            .orElseThrow(() -> new BusinessException(2420, "辅助核算维度不可用：" + dimType, HttpStatus.BAD_REQUEST));
    }

    private void markAuxiliaryValueUsed(AuxiliaryValueRecord value, String moduleName) {
        List<String> usedBy = value.usedBy() == null ? new ArrayList<>() : new ArrayList<>(value.usedBy());
        if (!usedBy.contains(moduleName)) {
            usedBy.add(moduleName);
            auxiliaryRepository.saveValue(new AuxiliaryValueRecord(
                value.id(),
                value.tenantCode(),
                value.dimCode(),
                value.valueCode(),
                value.valueName(),
                value.parentGroupId(),
                value.enabled(),
                value.remark(),
                usedBy,
                value.updatedAt()
            ));
        }
    }

    private void validateBalance(List<VoucherEntryRecord> entries) {
        BigDecimal totalDebit = entries.stream().map(VoucherEntryRecord::debitAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalCredit = entries.stream().map(VoucherEntryRecord::creditAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (totalDebit.compareTo(totalCredit) != 0) {
            throw new BusinessException(2409, "凭证借贷金额不平衡", HttpStatus.BAD_REQUEST);
        }
    }

    private BigDecimal money(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value).setScale(2, RoundingMode.HALF_UP);
    }

    private String internalNo(String tenantCode, int year, int month) {
        int seq = voucherRepository.nextInternalSequence(tenantCode, year, month);
        return "VCH-" + year + String.format("%02d", month) + "-" + String.format("%04d", seq);
    }

    private String internalNo(VoucherBusinessScope scope, String tenantCode, int year, int month) {
        if (scope == null) return internalNo(tenantCode, year, month);
        String prefix = "VCH-" + year + String.format("%02d", month) + "-";
        return nextAvailableNumber(prefix, new HashSet<>(voucherCoreMapper.findInternalNumbers(scope, year, month)));
    }

    private String internalNo(ExternalVoucherWriteScope scope, String tenantCode, int year, int month) {
        String prefix = "VCH-" + year + String.format("%02d", month) + "-";
        return nextAvailableNumber(prefix, new HashSet<>(voucherCoreMapper.findInternalNumbers(scope, year, month)));
    }

    static String nextAvailableNumber(String prefix, Set<String> occupiedNumbers) {
        if (prefix == null || occupiedNumbers == null) throw new IllegalArgumentException("凭证编号序号范围无效");
        long sequence = 1;
        while (true) {
            String candidate = prefix + String.format("%04d", sequence);
            if (!occupiedNumbers.contains(candidate)) return candidate;
            sequence = Math.incrementExact(sequence);
        }
    }

    private VoucherRecord bindVoucherType(Object scope, VoucherRecord voucher, String requestedCode) {
        List<VoucherCoreRow.Type> rows = scope instanceof ExternalVoucherWriteScope external
            ? voucherCoreMapper.findTypeRows(external) : voucherCoreMapper.findTypeRows((VoucherBusinessScope) scope);
        var matching = rows.stream().filter(type -> Objects.equals(type.voucherWord, voucher.voucherType())
            && (requestedCode == null || requestedCode.equals(type.typeCode))).toList();
        if (matching.size() != 1 || !Integer.valueOf(1).equals(matching.getFirst().enabled)) throw unresolvedNumberScope();
        return voucher.withStableVoucherType(matching.getFirst().typeCode);
    }

    private VoucherRecord typeForDraftChange(Object scope, VoucherRecord previous, VoucherRecord updated, String requestedCode) {
        if (Objects.equals(previous.voucherType(), updated.voucherType())
            && (requestedCode == null || requestedCode.equals(previous.voucherTypeId()))) return updated;
        return bindVoucherType(scope, updated, requestedCode);
    }

    private VoucherRecord assignFormalNumber(VoucherBusinessScope scope, VoucherRecord current) {
        int year = current.year(), month = current.month();
        if (scope == null) return current.withFormalNo(formalNo(current.tenantCode(), year, month, current.voucherType()), null);
        if (current.voucherTypeId() == null) throw unresolvedNumberScope();
        var type = voucherCoreMapper.findTypeRow(scope, current.voucherTypeId())
            .filter(row -> current.voucherTypeId().equals(row.typeCode)).orElseThrow(VoucherService::unresolvedNumberScope);
        if (type.numberPrefix == null || type.numberPrefix.isBlank()) throw unresolvedNumberScope();
        byte[] periodId = requireNumberPeriodId(scope, year, month);
        var currentRow = voucherCoreMapper.findVoucherRow(scope, current.voucherId()).orElseThrow(VoucherService::unresolvedNumberScope);
        if (!java.util.Arrays.equals(periodId, currentRow.periodId)) throw unresolvedNumberScope();
        var facts = voucherNumberFacts(scope, year, month, type.typeCode, periodId, null);
        if (!facts.unknown().isEmpty() || facts.occupied().containsKey(Integer.MAX_VALUE)) {
            throw unresolvedNumberScope();
        }
        int sequence = 1;
        Set<String> issuedNumbers = new HashSet<>();
        for (var occupied : facts.occupied().entrySet()) {
            if (occupied.getKey() != sequence || occupied.getValue().size() != 1
                || !issuedNumbers.add(occupied.getValue().getFirst().formalNo())) {
                throw unresolvedNumberScope();
            }
            sequence++;
        }
        String number = type.numberPrefix + String.format(java.util.Locale.ROOT, "%04d%02d-%04d", year, month, sequence);
        if (issuedNumbers.contains(number)) {
            throw unresolvedNumberScope();
        }
        return current.withFormalNo(number, sequence);
    }

    public record VoucherNumberReference(String voucherId, String businessNo, String formalNo) { }
    public record VoucherNumberDuplicate(int sequence, List<VoucherNumberReference> vouchers) { }
    public record VoucherNumberTextDuplicate(String formalNo, List<VoucherNumberReference> vouchers) { }
    public record VoucherNumberGap(int first, int last) { }
    public record VoucherNumberCheck(List<VoucherNumberGap> missing, List<VoucherNumberDuplicate> duplicates,
        List<VoucherNumberReference> unknown, List<VoucherNumberTextDuplicate> duplicateFormalNumbers) { }

    private record VoucherNumberFacts(java.util.NavigableMap<Integer, List<VoucherNumberReference>> occupied,
        List<VoucherNumberReference> unknown, Map<String, Map<Integer, List<VoucherNumberReference>>> issuedNumbers) { }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherNumberCheck checkNumbers(String tenantCode, int year, int month, String typeCode) {
        ensureCurrentTenant(tenantCode);
        if (year < 1 || year > 9999 || month < 1 || month > 12 || typeCode == null || typeCode.isBlank()) {
            throw new BusinessException(2445, "请选择有效的会计期间和凭证类型", HttpStatus.BAD_REQUEST);
        }
        try (VoucherBusinessScope scope = tenantTableRouteService.currentVoucherBusiness(
            tenantCode, VoucherBusinessAction.VOUCHER_VIEW)) {
            if (voucherCoreMapper.findTypeRow(scope, typeCode).filter(type -> typeCode.equals(type.typeCode)).isEmpty()) {
                throw unresolvedNumberScope();
            }
            byte[] periodId = requireNumberPeriodId(scope, year, month);
            var facts = voucherNumberFacts(scope, year, month, typeCode, periodId, currentViewFacts(scope));
            List<VoucherNumberGap> missing = new ArrayList<>();
            List<VoucherNumberDuplicate> duplicates = new ArrayList<>();
            int previous = 0;
            for (var entry : facts.occupied().entrySet()) {
                int sequence = entry.getKey();
                if (sequence - previous > 1) missing.add(new VoucherNumberGap(previous + 1, sequence - 1));
                if (entry.getValue().size() > 1) duplicates.add(new VoucherNumberDuplicate(sequence, List.copyOf(entry.getValue())));
                previous = sequence;
            }
            var duplicateFormalNumbers = facts.issuedNumbers().entrySet().stream()
                .filter(entry -> entry.getValue().size() > 1 || entry.getValue().getOrDefault(null, List.of()).size() > 1)
                .map(entry -> new VoucherNumberTextDuplicate(entry.getKey(),
                    entry.getValue().values().stream().flatMap(List::stream).toList())).toList();
            scope.requireViewFieldSession(voucherSessions);
            return new VoucherNumberCheck(List.copyOf(missing), List.copyOf(duplicates), List.copyOf(facts.unknown()),
                duplicateFormalNumbers);
        }
    }

    private byte[] requireNumberPeriodId(VoucherBusinessScope scope, int year, int month) {
        var ids = voucherCoreMapper.findFormalNumberPeriodIds(scope, year, month);
        if (ids == null || ids.size() != 1 || !VoucherFormalNumber.knownPeriodId(ids.getFirst())) throw unresolvedNumberScope();
        return ids.getFirst();
    }

    private byte[] requireVoucherPeriodId(Object scope, int year, int month) {
        if (scope instanceof VoucherBusinessScope business) return requireNumberPeriodId(business, year, month);
        if (scope instanceof ExternalVoucherWriteScope external) {
            String id = periodService.requireExternalVoucherPeriodId(external, year, month);
            byte[] bytes = id == null ? null : id.getBytes(StandardCharsets.UTF_8);
            if (!VoucherFormalNumber.knownPeriodId(bytes)) throw unresolvedNumberScope();
            return bytes;
        }
        throw new IllegalArgumentException("凭证期间查询作用域无效");
    }

    private VoucherNumberFacts voucherNumberFacts(VoucherBusinessScope scope, int year, int month,
        String typeCode, byte[] periodId, ViewFacts view) {
        var occupied = new java.util.TreeMap<Integer, List<VoucherNumberReference>>();
        List<VoucherNumberReference> unknown = new ArrayList<>();
        Map<String, Map<Integer, List<VoucherNumberReference>>> issuedNumbers = new LinkedHashMap<>();
        var rows = voucherCoreMapper.findFormalNumberRows(scope, year, month, periodId);
        if (rows == null) throw unresolvedNumberScope();
        for (var row : rows) {
            if (row == null || row.voucherId == null || row.voucherId <= 0) throw unresolvedNumberScope();
            if (row.voucherTypeId != null && !row.voucherTypeId.isBlank() && !typeCode.equals(row.voucherTypeId)) continue;
            if (VoucherFormalNumber.unposted(row)) continue;
            if (view != null && viewRoles(view, row.creatorUserId).isEmpty()) {
                throw new BusinessException(2402, "当前凭证数据范围不足以核对整个编号序列", HttpStatus.FORBIDDEN);
            }
            var reference = new VoucherNumberReference(row.voucherId.toString(), row.businessNo, row.formalNo);
            boolean sameCalendarMonth = Integer.valueOf(year).equals(row.year) && Integer.valueOf(month).equals(row.month);
            if (view != null && sameCalendarMonth && VoucherFormalNumber.issuedInPeriod(row, periodId)) {
                Integer sequence = row.sequenceNo != null && row.sequenceNo > 0 ? row.sequenceNo : null;
                issuedNumbers.computeIfAbsent(row.formalNo, number -> new LinkedHashMap<>())
                    .computeIfAbsent(sequence, index -> new ArrayList<>()).add(reference);
            }
            if (!sameCalendarMonth || !VoucherFormalNumber.verified(row, periodId)) {
                unknown.add(reference);
                continue;
            }
            occupied.computeIfAbsent(row.sequenceNo, ignored -> new ArrayList<>()).add(reference);
        }
        return new VoucherNumberFacts(occupied, unknown, issuedNumbers);
    }

    private static BusinessException unresolvedNumberScope() {
        return new BusinessException(2445, "凭证类型或原正式编号待核实", HttpStatus.CONFLICT);
    }

    private static String reversalSourceNumber(VoucherRecord voucher) {
        return voucher.formalNo() == null || voucher.formalNo().isBlank() ? voucher.internalNo() : voucher.formalNo();
    }

    private String formalNo(String tenantCode, int year, int month, String voucherType) {
        VoucherTypeRecord type = voucherRepository.findTypes(tenantCode).stream()
            .filter(record -> record.voucherWord().equals(voucherType))
            .findFirst()
            .orElse(new VoucherTypeRecord(
                tenantCode, voucherType, voucherType, voucherType, voucherType + "-", "MONTHLY", false, true, false
            ));
        int seq = voucherRepository.nextFormalSequence(tenantCode, year, month, voucherType, type.numberRule());
        return type.numberPrefix() + year + String.format("%02d", month) + "-" + String.format("%04d", seq);
    }

    private String currentOperator() {
        return permissionService.currentPrincipal().username();
    }

    private void notifyVoucherCreator(VoucherRecord voucher, NoticeType type, String eventKey, String title, String content) {
        authUserRepository.findByUsername(voucher.createdBy())
            .filter(user -> user.enabled() && !user.deleted() && user.tenantCodes().contains(voucher.tenantCode()))
            .ifPresent(user -> noticeService.publish(
                voucher.tenantCode(), user.userId(), eventKey, type, title, content,
                "/vouchers?voucherId=" + voucher.voucherId()
            ));
    }

    private void notifyVoucherReviewers(VoucherRecord voucher) {
        String eventKey = "voucher:" + voucher.voucherId() + ":pending-review:" + voucher.submissionVersion();
        if (tenantTableRouteService != null) {
            BusinessWriteRoute route = tenantTableRouteService.currentExclusiveWrite();
            if (!voucher.tenantCode().equals(route.getTenantCode())) {
                throw new TenantLifecycleFenceException("凭证复核通知来源与当前凭证企业不一致");
            }
            var intent = tenantTableRouteService.issueVoucherNoticeIntent(route);
            noticeService.publishToCurrentMembers(intent, eventKey, NoticeType.VOUCHER_PENDING_REVIEW,
                "凭证待复核", "凭证 " + voucher.internalNo() + " 待复核。",
                "/vouchers?voucherId=" + voucher.voucherId());
            return;
        }
        authUserRepository.findByTenant(voucher.tenantCode()).stream()
            .filter(user -> user.enabled() && !user.deleted())
            .filter(user -> user.roleCodes().contains("finance_manager") || user.roleCodes().contains("finance_staff"))
            .forEach(user -> noticeService.publish(
                voucher.tenantCode(), user.userId(), eventKey,
                NoticeType.VOUCHER_PENDING_REVIEW,
                "凭证待复核", "凭证 " + voucher.internalNo() + " 待复核。", "/vouchers?voucherId=" + voucher.voucherId()
            ));
    }

    private void publishPendingReview(VoucherBusinessScope scope, VoucherRecord voucher) {
        var route = tenantTableRouteService.currentExclusiveWrite();
        var actual = voucherCoreMapper.findVoucherRow(scope, voucher.voucherId())
            .orElseThrow(() -> new TenantLifecycleFenceException("凭证待复核结果不存在"));
        requirePendingReviewRow(voucher, actual);
        if (!route.getTenantCode().equals(voucher.tenantCode())) {
            throw new TenantLifecycleFenceException("凭证待复核结果与提交事实不符");
        }
        var intent = tenantTableRouteService.issueVoucherNoticeIntent(scope);
        noticeService.publishVoucherNotice(new VoucherNoticeProof(scope, route, intent, actual,
            allowSameAuditor(voucher.tenantCode()), NoticeType.VOUCHER_PENDING_REVIEW, null));
    }

    private void publishPendingReview(ExternalVoucherWriteScope scope, VoucherWriteTarget target, VoucherRecord voucher) {
        var actual = voucherCoreMapper.findVoucherRow(scope, voucher.voucherId())
            .orElseThrow(() -> new TenantLifecycleFenceException("外部凭证待复核结果不存在"));
        requirePendingReviewRow(voucher, actual);
        target.requireCurrent();
        var actor = scope.auditIdentity();
        var commandEventId = target.commandEventId();
        var actorUserId = actor.operatorUserId();
        boolean externalActor = "EXTERNAL_API".equals(actor.actorKind()) && actorUserId == null;
        boolean currentUser = Set.of("USER", "PLATFORM_USER").contains(actor.actorKind()) && actorUserId != null && actorUserId > 0;
        if (commandEventId == null || commandEventId <= 0 || !scope.getTenantCode().equals(voucher.tenantCode())
            || (!externalActor && !currentUser)) throw new TenantLifecycleFenceException("外部凭证待复核通知主体不可核");
        var intent = tenantTableRouteService.issueVoucherNoticeIntent(scope);
        noticeService.publishVoucherNotice(new VoucherNoticeProof(null, null, scope, intent, actual,
            allowSameAuditor(voucher.tenantCode()), actor.actorKind(), actorUserId,
            "external-request-event:" + commandEventId, NoticeType.VOUCHER_PENDING_REVIEW));
    }

    private void publishHomeReviewReturn(VoucherBusinessScope scope, VoucherRecord voucher) {
        var actual = voucherCoreMapper.findVoucherRow(scope, voucher.voucherId())
            .orElseThrow(() -> new TenantLifecycleFenceException("凭证复核退回结果不存在"));
        if (!Long.valueOf(voucher.voucherId()).equals(actual.voucherId) || !"草稿".equals(actual.status)
            || !Integer.valueOf(voucher.submissionVersion()).equals(actual.submissionVersion) || actual.submissionVersion < 0
            || !Integer.valueOf(0).equals(actual.everPosted) || !Objects.equals(scope.targetCreatorUserId(), actual.creatorUserId)) {
            throw new TenantLifecycleFenceException("凭证复核退回结果与原对象不一致");
        }
        var source = voucherReviewAuditIdentity(VoucherAuditOperation.RETURN, actual.businessNo, actual.submissionVersion);
        var intent = tenantTableRouteService.issueVoucherNoticeIntent(scope);
        noticeService.publishVoucherNotice(new VoucherNoticeProof(scope, tenantTableRouteService.currentExclusiveWrite(),
            intent, actual, false, NoticeType.VOUCHER_REVIEW_RETURNED,
            source == null ? null : source.sourceNamespace() + ":" + source.eventKey()));
    }

    private void publishVoucherPosted(VoucherBusinessScope scope, VoucherRecord voucher) {
        var actual = voucherCoreMapper.findVoucherRow(scope, voucher.voucherId())
            .orElseThrow(() -> new TenantLifecycleFenceException("凭证记账结果不存在"));
        if (!Long.valueOf(voucher.voucherId()).equals(actual.voucherId) || !"已记账".equals(actual.status)
            || !Integer.valueOf(voucher.submissionVersion()).equals(actual.submissionVersion) || actual.submissionVersion < 0
            || !Integer.valueOf(1).equals(actual.everPosted) || voucher.postedAt() == null
            || !voucher.postedAt().toString().equals(actual.postedAt) || !Objects.equals(scope.targetCreatorUserId(), actual.creatorUserId)) {
            throw new TenantLifecycleFenceException("凭证记账结果与原对象不一致");
        }
        var source = voucherPostingAuditIdentity(actual.businessNo);
        var intent = tenantTableRouteService.issueVoucherNoticeIntent(scope);
        noticeService.publishVoucherNotice(new VoucherNoticeProof(scope, tenantTableRouteService.currentExclusiveWrite(),
            intent, actual, false, NoticeType.VOUCHER_POSTED, source == null ? null : source.sourceNamespace() + ":" + source.eventKey()));
    }

    private static void requirePendingReviewRow(VoucherRecord expected, VoucherCoreRow.Voucher actual) {
        if (!Long.valueOf(expected.voucherId()).equals(actual.voucherId) || !"待复核".equals(actual.status)
            || !Integer.valueOf(expected.submissionVersion()).equals(actual.submissionVersion) || actual.submissionVersion <= 0
            || !Integer.valueOf(0).equals(actual.everPosted)) {
            throw new TenantLifecycleFenceException("凭证待复核结果与提交事实不符");
        }
    }

    private record VoucherWriteContext(VoucherRecord voucher, BusinessWriteRoute route, VoucherOwnerProof ownerProof,
        Long draftRevision, Integer manualOriginVerified, byte[] periodId) { }
}
