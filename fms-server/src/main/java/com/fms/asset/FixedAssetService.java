package com.fms.asset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.audit.AuditService;
import com.fms.audit.TenantAssetFundBusinessAudit;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.businessvoucher.BusinessVoucherLink;
import com.fms.businessvoucher.BusinessVoucherLinkService;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import com.fms.period.AccountingPeriodService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AssetBusinessAction;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class FixedAssetService {
    private static final ObjectMapper AUDIT_JSON = new ObjectMapper();
    private static final String CARD_CREATE_ACTION = "新增固定资产卡片";
    private static final String CARD_DELETE_ACTION = "删除固定资产卡片";
    private static final String CARD_TARGET = "固定资产";
    private static final String POSTING_BUSINESS = "固定资产-资产入账";
    private static final String POSTING_ACTION = "ASSET_POSTING";
    private static final Set<String> METHODS = Set.of("平均年限法", "工作量法", "双倍余额递减法", "年数总和法");
    private static final Set<String> STATUSES = Set.of("IN_USE", "IDLE", "MAINTENANCE");
    private static final BigDecimal MAX_CARD_AMOUNT = new BigDecimal("999999999999.999999");
    private final FixedAssetRepository repository;
    private final AssetDepreciationBatchRepository depreciationBatchRepository;
    private final FixedAssetReferenceCatalog referenceCatalog;
    private final ApplicationEventPublisher eventPublisher;
    private final BusinessVoucherLinkService linkService;
    private final AccountingPeriodService periodService;
    private final AuditService auditService;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final TenantTableRouteService routes;
    private final FixedAssetMapper fixedAssetMapper;
    private TenantAssetFundBusinessAudit moduleAudit;

    public FixedAssetService(FixedAssetRepository repository, FixedAssetReferenceCatalog referenceCatalog) {
        this(repository, new InMemoryAssetDepreciationBatchRepository(), referenceCatalog, null, null, null, null, null);
    }

    public FixedAssetService(
        FixedAssetRepository repository,
        FixedAssetReferenceCatalog referenceCatalog,
        ApplicationEventPublisher eventPublisher,
        BusinessVoucherLinkService linkService,
        AccountingPeriodService periodService
    ) {
        this(repository, new InMemoryAssetDepreciationBatchRepository(), referenceCatalog, eventPublisher,
            linkService, periodService, null, null);
    }

    public FixedAssetService(
        FixedAssetRepository repository,
        FixedAssetReferenceCatalog referenceCatalog,
        ApplicationEventPublisher eventPublisher,
        BusinessVoucherLinkService linkService,
        AccountingPeriodService periodService,
        AuditService auditService
    ) {
        this(repository, new InMemoryAssetDepreciationBatchRepository(), referenceCatalog, eventPublisher,
            linkService, periodService, auditService, null);
    }

    public FixedAssetService(
        FixedAssetRepository repository,
        AssetDepreciationBatchRepository depreciationBatchRepository,
        FixedAssetReferenceCatalog referenceCatalog,
        ApplicationEventPublisher eventPublisher,
        BusinessVoucherLinkService linkService,
        AccountingPeriodService periodService,
        AuditService auditService,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this(repository, depreciationBatchRepository, referenceCatalog, eventPublisher, linkService,
            periodService, auditService, lifecycleWriteGuard, null);
    }

    public FixedAssetService(
        FixedAssetRepository repository,
        AssetDepreciationBatchRepository depreciationBatchRepository,
        FixedAssetReferenceCatalog referenceCatalog,
        ApplicationEventPublisher eventPublisher,
        BusinessVoucherLinkService linkService,
        AccountingPeriodService periodService,
        AuditService auditService,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService routes
    ) {
        this(repository, depreciationBatchRepository, referenceCatalog, eventPublisher, linkService,
            periodService, auditService, lifecycleWriteGuard, routes, null);
    }

    public FixedAssetService(
        FixedAssetRepository repository,
        AssetDepreciationBatchRepository depreciationBatchRepository,
        FixedAssetReferenceCatalog referenceCatalog,
        ApplicationEventPublisher eventPublisher,
        BusinessVoucherLinkService linkService,
        AccountingPeriodService periodService,
        AuditService auditService,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService routes,
        AssetDepreciationBatchMapper depreciationBatchMapper
    ) {
        this(repository, depreciationBatchRepository, referenceCatalog, eventPublisher, linkService,
            periodService, auditService, lifecycleWriteGuard, routes, depreciationBatchMapper, null);
    }

    @Autowired
    public FixedAssetService(
        FixedAssetRepository repository,
        AssetDepreciationBatchRepository depreciationBatchRepository,
        FixedAssetReferenceCatalog referenceCatalog,
        ApplicationEventPublisher eventPublisher,
        BusinessVoucherLinkService linkService,
        AccountingPeriodService periodService,
        AuditService auditService,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService routes,
        AssetDepreciationBatchMapper depreciationBatchMapper,
        FixedAssetMapper fixedAssetMapper
    ) {
        this.repository = repository;
        this.depreciationBatchRepository = depreciationBatchRepository;
        this.referenceCatalog = referenceCatalog;
        this.eventPublisher = eventPublisher;
        this.linkService = linkService;
        this.periodService = periodService;
        this.auditService = auditService;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.routes = routes;
        this.fixedAssetMapper = fixedAssetMapper;
    }

    @Autowired
    public void setModuleAudit(TenantAssetFundBusinessAudit moduleAudit) {
        this.moduleAudit = moduleAudit;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<FixedAsset> list(String tenantCode) {
        try (AssetBusinessScope scope = assetScope(tenantCode, AssetBusinessAction.ASSET_VIEW)) {
            return repository.findByTenant(scope, tenantCode);
        }
    }

    AssetBusinessScope exportScope(String tenantCode) {
        AssetBusinessScope scope = assetScope(tenantCode, AssetBusinessAction.ASSET_EXPORT);
        if (scope == null) throw new TenantLifecycleFenceException("缺少资产导出企业授权");
        try {
            scope.requireExportDataScope();
            return scope;
        } catch (RuntimeException | Error failure) {
            scope.close();
            throw failure;
        }
    }

    List<FixedAsset> cardsForExport(AssetBusinessScope scope, String tenantCode) {
        scope.requireExportDataScope();
        return repository.findByTenant(scope, tenantCode);
    }

    void auditCardExport(AssetBusinessScope scope, FixedAssetExportRequest request, int count, String scopeHash) {
        scope.checkCurrentAction();
        var result = AUDIT_JSON.createObjectNode();
        result.put("scope", request.scope().name());
        result.put("format", request.format());
        result.put("count", count);
        result.put("assetIdsSha256", scopeHash);
        requireModuleAudit().beginAsset(scope, "导出资产卡片", "固定资产", request.scope().name())
            .appendSuccess("{}", result.toString());
        scope.checkCurrentAction();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FixedAsset detail(String tenantCode, long assetId) {
        try (AssetBusinessScope scope = assetScope(tenantCode, AssetBusinessAction.ASSET_VIEW)) {
            return requireAsset(scope, tenantCode, assetId);
        }
    }

    FixedAsset detail(AssetBusinessScope scope, String tenantCode, long assetId) {
        return requireAsset(scope, tenantCode, assetId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FixedAsset create(FixedAssetCommand command) {
        try (AssetBusinessScope scope = assetScope(command.tenantCode(), AssetBusinessAction.ASSET_MANAGE)) {
            return createInScope(scope, command, cardCostSource(scope, CARD_CREATE_ACTION));
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FixedAsset createImportedCard(FixedAssetCommand command) {
        try (AssetBusinessScope scope = importScope(command.tenantCode())) {
            return createImportedCard(scope, command);
        }
    }

    FixedAsset createImportedCard(AssetBusinessScope scope, FixedAssetCommand command) {
        Long actor = scope == null ? null : scope.requireImportActorUserId();
        return createImportedCard(scope, command, FixedAssetCostBasis.source("导入资产卡片", actor, cardCostRequestId()));
    }

    FixedAsset createImportedCard(AssetBusinessScope scope, FixedAssetCommand command, ObjectNode source) {
        if (scope != null) scope.requireImportActorUserId();
        requireAvailableImportName(scope, command);
        return createInScope(scope, command, source);
    }

    AssetBusinessScope importScope(String tenantCode) {
        return assetScope(tenantCode, AssetBusinessAction.ASSET_IMPORT);
    }

    void checkImportedCard(AssetBusinessScope scope, FixedAssetCommand command) {
        requireAvailableImportName(scope, command);
        if (periodService != null) {
            LocalDate date = command.capitalizationDate();
            periodService.checkAssetImportPreviewPeriod(scope, date.getYear(), date.getMonthValue());
        }
        if (!command.assetCode().isBlank()
            && repository.findByTenantAndCode(scope, command.tenantCode(), command.assetCode()).isPresent()) {
            throw badRequest(4601, "资产编码已存在");
        }
        validate(command, scope, null, null);
    }

    private void requireAvailableImportName(AssetBusinessScope scope, FixedAssetCommand command) {
        if (command.assetName() == null || command.assetName().isBlank()) {
            throw badRequest(4631, "资产名称不能为空");
        }
        if (importNameExists(scope, command)) {
            throw badRequest(4632, "资产名称重复");
        }
    }

    private boolean importNameExists(AssetBusinessScope scope, FixedAssetCommand command) {
        if (scope == null) {
            return repository.findByTenant(command.tenantCode()).stream()
                .anyMatch(asset -> command.assetName().equals(asset.assetName()));
        }
        scope.beforeSql();
        try {
            return requireFixedAssetMapper().selectIdByExactName(scope, command.assetName()) != null;
        } finally {
            scope.afterSql();
        }
    }

    private FixedAsset createInScope(AssetBusinessScope scope, FixedAssetCommand command, ObjectNode source) {
        guardTenant(command.tenantCode());
        ensurePeriodWritable(scope, command.tenantCode(), command.capitalizationDate(), "新增固定资产");
        String assetCode = command.assetCode().isBlank()
            ? nextAssetCode(scope, command.tenantCode()) : command.assetCode();
        if (repository.findByTenantAndCode(scope, command.tenantCode(), assetCode).isPresent()) {
            throw badRequest(4601, "资产编码已存在");
        }
        Validated validated = validate(command, scope, null, source);
        LocalDateTime now = LocalDateTime.now();
        var pending = scope == null ? null : reserveCardCreationAudit();
        FixedAsset expected = toAsset(repository.nextId(scope), assetCode, command,
            validated, BigDecimal.ZERO, "PENDING", false, now, now);
        var created = repository.saveNew(scope, expected);
        FixedAsset saved = requireWrittenCard(scope, expected, created.asset());
        if (pending == null) {
            recordLegacyAudit(CARD_CREATE_ACTION, saved.tenantCode(), saved.assetId(), "-", saved);
        } else {
            var audit = beginCardAudit(scope, CARD_CREATE_ACTION, saved.assetId());
            if (created.databaseGeneratedId() == null) {
                audit.appendSuccess("{}", cardAuditSnapshot(saved, null, null));
            } else {
                audit.appendAssetCardChange(new CardAuditProof(scope, saved, created.databaseGeneratedId(), true));
            }
            pending.appended = true;
        }
        if (eventPublisher != null) {
            eventPublisher.publishEvent(new FixedAssetCreatedEvent(saved.tenantCode(), saved.assetId()));
        }
        return saved;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FixedAsset update(String tenantCode, long assetId, FixedAssetCommand command) {
        try (AssetBusinessScope scope = assetScope(tenantCode, AssetBusinessAction.ASSET_MANAGE)) {
            guardTenant(tenantCode);
            FixedAsset current = requireAsset(scope, tenantCode, assetId);
            if (!command.tenantCode().equals(tenantCode) || !command.assetCode().equals(current.assetCode())) {
                throw badRequest(4602, "资产编码不能在编辑时修改");
            }
            if (current.status().equals("DISPOSED")) {
                throw badRequest(4603, "已处置资产不能修改财务信息");
            }
            Validated validated = validate(command, scope, current, cardCostSource(scope, "编辑固定资产卡片"));
            boolean financialChange = hasFinancialChange(current, command, validated);
            if (financialChange) {
                ensurePeriodWritable(scope, tenantCode, current.capitalizationDate(), "修改固定资产财务信息");
            }
            BusinessVoucherLink link = findPostingLink(scope, tenantCode, assetId);
            if (financialChange && link != null && "REVIEWED".equals(link.linkStatus())) {
                throw badRequest(4638, "关联凭证已复核，请先退回凭证后再更新资产财务信息");
            }
            if (financialChange && link != null && "PENDING_REVIEW".equals(link.linkStatus())) {
                throw badRequest(4637, "关联凭证待复核，请先退回凭证后再更新资产财务信息");
            }
            if (financialChange && link != null && "POSTED".equals(link.linkStatus())) {
                throw badRequest(4639, "关联凭证已记账，请先按反记账或调整流程处理");
            }
            if (scope != null && canonicalCard(toAsset(current.assetId(), current.assetCode(), command, validated,
                current.accumulatedDepreciation(), current.postingStatus(), current.fullyDepreciated(),
                current.createdAt(), current.updatedAt()), current.assetId()).equals(current)) {
                return current;
            }
            var audit = beginCardAudit(scope, "编辑固定资产卡片", assetId);
            FixedAsset saved = saveCard(scope, toAsset(
                current.assetId(), current.assetCode(), command, validated, current.accumulatedDepreciation(),
                current.postingStatus(), current.fullyDepreciated(), current.createdAt(), LocalDateTime.now()
            ));
            BusinessVoucherLink writtenLink = link;
            if (financialChange && link != null && "DRAFT".equals(link.linkStatus())) {
                if (scope == null) {
                    linkService.markBusinessChanged(tenantCode, POSTING_BUSINESS, assetId, POSTING_ACTION);
                } else {
                    linkService.markBusinessChanged(scope, POSTING_BUSINESS, assetId, POSTING_ACTION);
                    writtenLink = requireChangedPostingLink(link, findPostingLink(scope, tenantCode, assetId));
                }
            }
            if (audit == null) {
                recordLegacyAudit("编辑固定资产卡片", tenantCode, assetId, current, saved);
            } else {
                audit.appendSuccess(cardAuditSnapshot(current, link, null), cardAuditSnapshot(saved, writtenLink, current));
            }
            return saved;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(String tenantCode, long assetId) {
        try (AssetBusinessScope scope = assetScope(tenantCode, AssetBusinessAction.ASSET_MANAGE)) {
            guardTenant(tenantCode);
            FixedAsset current = requireAsset(scope, tenantCode, assetId);
            ensurePeriodWritable(scope, tenantCode, current.capitalizationDate(), "删除固定资产");
            if (scope != null) {
                var blockers = readDeleteBlockers(scope, current);
                if (!blockers.isEmpty()) {
                    throw new BusinessException(4605, blockers.stream().map(DeleteBlocker::label).distinct()
                        .collect(java.util.stream.Collectors.joining("、", "资产卡片仍有以下引用或历史：", "，不能删除")),
                        HttpStatus.CONFLICT);
                }
            } else {
                requireLegacyCardDeleteAllowed(tenantCode, current);
            }
            var audit = beginCardAudit(scope, CARD_DELETE_ACTION, assetId);
            repository.delete(scope, tenantCode, assetId);
            if (scope == null) {
                recordLegacyAudit(CARD_DELETE_ACTION, tenantCode, assetId, current, "-");
            } else {
                if (repository.findById(scope, tenantCode, assetId).isPresent()) {
                    throw invalidCardWrite();
                }
                audit.appendAssetCardChange(new CardAuditProof(scope, current, assetId, false));
            }
        }
    }

    private void requireLegacyCardDeleteAllowed(String tenantCode, FixedAsset current) {
        long assetId = current.assetId();
        if ("DISPOSED".equals(current.status())) {
            throw badRequest(4605, "已处置资产不能删除");
        }
        if (findPostingLink(null, tenantCode, assetId) != null) {
            throw badRequest(4640, "资产已关联入账凭证，不能删除");
        }
        if (depreciationBatchRepository.findByTenant(tenantCode).stream()
            .flatMap(batch -> batch.details().stream()).anyMatch(detail -> detail.assetId() == assetId)) {
            throw badRequest(4604, "资产存在折旧记录，不能删除");
        }
    }

    public record DeleteBlocker(String label, String state, String count, String entry) {}
    public record DeletePrecheck(String assetId, List<DeleteBlocker> blockers) {}

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public DeletePrecheck deletePrecheck(String tenantCode, long assetId) {
        try (var scope = assetScope(tenantCode, AssetBusinessAction.ASSET_DELETE_PREFLIGHT)) {
            if (scope == null) throw invalidCardWrite();
            var asset = requireAsset(scope, tenantCode, assetId);
            var blockers = readDeleteBlockers(scope, asset);
            scope.checkCurrentAction();
            return new DeletePrecheck(Long.toString(assetId), List.copyOf(blockers));
        }
    }

    private List<DeleteBlocker> readDeleteBlockers(AssetBusinessScope scope, FixedAsset asset) {
        var rows = requireFixedAssetMapper().findDeleteReferences(scope, asset.assetId());
        if (rows == null) throw invalidCardWrite();
        List<DeleteBlocker> blockers = new java.util.ArrayList<>();
        for (var reference : rows) {
            if (reference == null || reference.kind() == null || reference.referenceCount() <= 0) throw invalidCardWrite();
            String state = reference.state() == null || reference.state().isBlank() ? "待核" : reference.state();
            String count = Long.toString(reference.referenceCount());
            blockers.add(switch (reference.kind()) {
                case "ATTACHMENT" -> new DeleteBlocker("附件关联", "仍关联", count, "资产卡片的附件");
                case "WORKLOAD" -> new DeleteBlocker("工作量记录", "已有记录", count, "折旧工作量");
                case "DEPRECIATION" -> new DeleteBlocker("折旧明细", "已有记录", count, "折旧批次");
                case "DISPOSAL" -> new DeleteBlocker("资产处置", state, count, "资产处置记录");
                case "INVENTORY" -> new DeleteBlocker("资产盘点", state, count, "资产盘点记录");
                case "POSTING" -> new DeleteBlocker("入账凭证关联", state, count, "资产卡片的入账详情");
                default -> throw invalidCardWrite();
            });
        }
        if ("DISPOSED".equals(asset.status()) && rows.stream().noneMatch(row -> "DISPOSAL".equals(row.kind()))) {
            blockers.add(new DeleteBlocker("卡片处置状态", "已处置，原记录待核", null, "资产处置记录"));
        }
        if (!"PENDING".equals(asset.postingStatus()) && rows.stream().noneMatch(row -> "POSTING".equals(row.kind()))) {
            blockers.add(new DeleteBlocker("卡片入账状态", "原关联待核", null, "资产卡片的入账详情"));
        }
        if (asset.accumulatedDepreciation() != null && asset.accumulatedDepreciation().signum() != 0
            && rows.stream().noneMatch(row -> "DEPRECIATION".equals(row.kind()))) {
            blockers.add(new DeleteBlocker("累计折旧", "已有账面结果，来源待核", null, "折旧批次"));
        }
        return blockers;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FixedAsset updatePostingStatus(String tenantCode, long assetId, String postingStatus) {
        guardTenant(tenantCode);
        try (AssetBusinessScope scope = assetScope(tenantCode, AssetBusinessAction.ASSET_MANAGE)) {
            return repository.save(scope, requireAsset(scope, tenantCode, assetId).withPostingStatus(postingStatus));
        }
    }

    FixedAsset updatePostingStatus(AssetBusinessScope scope, String tenantCode, long assetId, String postingStatus) {
        return repository.save(scope, requireAsset(scope, tenantCode, assetId).withPostingStatus(postingStatus));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<String> dimensionConfig(String tenantCode) {
        try (AssetBusinessScope scope = assetScope(tenantCode, AssetBusinessAction.DIMENSION_CONFIG_VIEW)) {
            return List.copyOf(repository.dimensionConfig(scope, tenantCode));
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<String> updateDimensionConfig(String tenantCode, List<String> dimensionCodes) {
        try (AssetBusinessScope scope = assetScope(tenantCode, AssetBusinessAction.DIMENSION_CONFIG_MANAGE)) {
            guardTenant(tenantCode);
            LinkedHashSet<String> unique = new LinkedHashSet<>(dimensionCodes == null ? List.of() : dimensionCodes);
            unique.add("DEPARTMENT");
            for (String code : unique) {
                if (code == null || code.isBlank()) throw badRequest(4613, "辅助核算维度编码不能为空");
                if (scope != null && !referenceCatalog.dimensionTypeEnabled(scope, code)) {
                    throw badRequest(4613, "辅助核算维度不存在或已停用：" + code);
                }
            }
            List<String> expected = List.copyOf(unique);
            if (scope == null) return repository.saveDimensionConfig(null, tenantCode, expected);
            var before = readStoredDimensionConfig(scope);
            if (before != null && expected.equals(before.toDimensionCodes())) return expected;
            var audit = requireModuleAudit().beginAsset(scope, "修改固定资产卡片维度配置", "固定资产维度配置", "1");
            repository.saveDimensionConfig(scope, tenantCode, expected);
            var written = readStoredDimensionConfig(scope);
            if (written == null || !expected.equals(written.toDimensionCodes())) {
                throw new TenantLifecycleFenceException("固定资产维度配置写入与实际读回不一致");
            }
            audit.appendSuccess(dimensionConfigAuditSnapshot(before), dimensionConfigAuditSnapshot(written));
            return written.toDimensionCodes();
        }
    }

    private FixedAssetDimensionConfigRow readStoredDimensionConfig(AssetBusinessScope scope) {
        scope.beforeSql();
        try {
            return requireFixedAssetMapper().selectDimensionConfig(scope);
        } finally {
            scope.afterSql();
        }
    }

    private static String dimensionConfigAuditSnapshot(FixedAssetDimensionConfigRow row) {
        if (row == null) return "{}";
        var facts = AUDIT_JSON.createObjectNode().put("configId", Integer.toString(row.configId()));
        facts.set("dimensionCodes", AUDIT_JSON.valueToTree(row.toDimensionCodes()));
        return facts.toString();
    }

    private Validated validate(FixedAssetCommand command, AssetBusinessScope scope, FixedAsset current, ObjectNode source) {
        AssetCategory category = null;
        if (current == null || !current.categoryCode().equals(command.categoryCode())) {
            category = scope == null ? referenceCatalog.category(command.tenantCode(), command.categoryCode())
                : referenceCatalog.category(scope, command.categoryCode());
            if (category == null || !category.enabled()) {
                throw badRequest(4605, "必须选择已启用资产分类");
            }
        }
        if (command.purchaseDate().isAfter(LocalDate.now())) {
            throw badRequest(4606, "购置日期不能晚于当前日期");
        }
        if (command.capitalizationDate().isBefore(command.purchaseDate())) {
            throw badRequest(4607, "启用日期不能早于购置日期");
        }
        requirePositive(command.originalValue(), "原值必须大于 0");
        requireNonNegative(command.taxAmount(), "税额不能小于 0");
        requireNonNegative(command.freightAmount(), "运费不能小于 0");
        requireNonNegative(command.installationAmount(), "安装费不能小于 0");
        requireEnteredAmount(command.originalValue(), current == null ? null : current.originalValue(), "原值");
        requireCardAmountCapacity(command.taxAmount(), "税额");
        requireEnteredAmount(command.freightAmount(), current == null ? null : current.freightAmount(), "运费");
        requireEnteredAmount(command.installationAmount(), current == null ? null : current.installationAmount(), "安装费");
        String defaultMethod = category == null ? current.depreciationMethod() : category.defaultMethod();
        int defaultUsefulYears = category == null ? current.defaultUsefulYears() : category.defaultUsefulYears();
        BigDecimal defaultResidualRate = category == null ? current.residualRate() : category.residualRate();
        String method = command.depreciationMethod().isBlank() ? defaultMethod : command.depreciationMethod();
        if (!METHODS.contains(method)) {
            throw badRequest(4608, "折旧方法不正确");
        }
        if (method.equals("工作量法")) {
            requirePositive(command.totalWorkload(), "工作量法必须填写大于 0 的总工作量");
        } else if (command.totalWorkload() != null) {
            throw badRequest(4609, "非工作量法不能填写总工作量");
        }
        if (!STATUSES.contains(command.status())) {
            throw badRequest(4610, "资产状态不正确");
        }
        int usefulYears = command.defaultUsefulYears() > 0 ? command.defaultUsefulYears() : defaultUsefulYears;
        BigDecimal residualRate = command.residualRate() == null ? defaultResidualRate : command.residualRate();
        if (residualRate.compareTo(BigDecimal.ZERO) < 0 || residualRate.compareTo(new BigDecimal("100")) > 0) {
            throw badRequest(4611, "残值率必须在 0 到 100 之间");
        }
        CardDimensions dimensions = resolveCardDimensions(command, scope, current);
        CostAmounts amounts = confirmCardCost(command, current, residualRate, source);
        return new Validated(method, usefulYears, residualRate, amounts.cost(), amounts.residual(), dimensions, amounts.basis());
    }

    private CostAmounts confirmCardCost(FixedAssetCommand command, FixedAsset current, BigDecimal rate, ObjectNode source) {
        boolean costChanged = current == null || hasCostChange(current, command);
        if (!costChanged && sameAmount(current.residualRate(), rate)) {
            return new CostAmounts(current.capitalizationValue(), current.residualValue(), current.costBasis());
        }
        if (!costChanged && current.costBasis() == null) {
            if (current.capitalizationValue() == null) {
                throw new BusinessException(4641, "原资本化金额待核，无法确认本次预计残值", HttpStatus.CONFLICT);
            }
            var residual = FixedAssetCostBasis.confirm(current.capitalizationValue().multiply(rate).movePointLeft(2));
            return new CostAmounts(current.capitalizationValue(), residual, null);
        }

        var capitalizableTax = costPart(command.capitalizableTaxAmount(), current == null ? null : current.capitalizableTaxAmount(),
            "可资本化税费");
        var deductibleTax = costPart(command.deductibleTaxAmount(), current == null ? null : current.deductibleTaxAmount(),
            "可抵扣税额");
        var other = costPart(command.otherCapitalizableAmount(), current == null ? null : current.otherCapitalizableAmount(),
            "其他可资本化成本");
        if (command.taxAmount().signum() != 0 && (capitalizableTax == null || deductibleTax == null)) {
            throw new BusinessException(4641, "须区分可资本化税费和可抵扣税额", HttpStatus.CONFLICT);
        }
        if (capitalizableTax == null) capitalizableTax = BigDecimal.ZERO;
        if (deductibleTax == null) deductibleTax = BigDecimal.ZERO;
        if (other == null) other = BigDecimal.ZERO;
        if (command.taxAmount().compareTo(capitalizableTax.add(deductibleTax)) != 0) {
            throw badRequest(4641, "可资本化税费与可抵扣税额合计必须等于购置税额");
        }
        var exactCost = command.originalValue().add(capitalizableTax).add(command.freightAmount())
            .add(command.installationAmount()).add(other);
        var cost = costChanged ? FixedAssetCostBasis.confirm(exactCost) : current.capitalizationValue();
        if (cost == null || !costChanged && !sameAmount(FixedAssetCostBasis.confirm(exactCost), cost)) {
            throw new TenantLifecycleFenceException("现有资产卡片成本依据与确认值不一致");
        }
        requireCardAmountCapacity(cost, "资本化金额");
        var exactResidual = cost.multiply(rate).movePointLeft(2);
        var residual = FixedAssetCostBasis.confirm(exactResidual);
        var basis = FixedAssetCostBasis.from(command, source, capitalizableTax, deductibleTax, other, rate, exactCost,
            cost, exactResidual, residual);
        return new CostAmounts(cost, residual, basis);
    }

    private BigDecimal costPart(BigDecimal submitted, BigDecimal saved, String label) {
        if (submitted == null) return saved;
        requireNonNegative(submitted, label + "不能小于 0");
        requireEnteredAmount(submitted, saved, label);
        return submitted;
    }

    private static ObjectNode cardCostSource(AssetBusinessScope scope, String action) {
        Long actor = scope == null ? null : scope.requireCardEditorUserId();
        return FixedAssetCostBasis.source(action, actor, cardCostRequestId());
    }

    static String cardCostRequestId() {
        var request = RequestContextHolder.get();
        return request == null ? null : request.requestId();
    }

    private CardDimensions resolveCardDimensions(FixedAssetCommand command, AssetBusinessScope scope, FixedAsset current) {
        Map<String, String> requested = command.dimensions();
        if (requested == null && current != null) return new CardDimensions(current.dimensions(), current.dimensionBindings());
        String department = requested == null ? null : requested.get("DEPARTMENT");
        if (department == null || department.isBlank()) {
            throw badRequest(4612, "使用部门不能为空");
        }
        Map<String, String> saved = current == null ? Map.of() : current.dimensionsOrEmpty();
        Map<String, FixedAssetDimensionBinding> savedBindings = current == null ? Map.of() : current.dimensionBindings();
        var bindings = new LinkedHashMap<String, FixedAssetDimensionBinding>();
        if (requested.equals(saved)) return new CardDimensions(requested, savedBindings);
        List<String> configured = repository.dimensionConfig(scope, command.tenantCode());
        for (Map.Entry<String, String> entry : requested.entrySet()) {
            String code = entry.getKey();
            String value = entry.getValue();
            var existing = savedBindings.get(code);
            if (Objects.equals(saved.get(code), value)) {
                if (existing != null) bindings.put(code, existing);
                continue;
            }
            if (!configured.contains(code)) {
                throw badRequest(4613, "卡片未启用辅助核算维度：" + code);
            }
            var binding = scope == null ? null : referenceCatalog.findDimensionBinding(scope, code, value);
            if (scope == null ? !referenceCatalog.dimensionValueEnabled(command.tenantCode(), code, value) : binding == null) {
                String label = code.equals("DEPARTMENT") ? "部门维度值" : "辅助核算维度值";
                throw badRequest(4614, label + "不存在或已停用");
            }
            if (binding != null) bindings.put(code, binding);
        }
        return new CardDimensions(requested, Map.copyOf(bindings));
    }

    private FixedAsset toAsset(
        long assetId, String assetCode, FixedAssetCommand command, Validated validated,
        BigDecimal accumulatedDepreciation, String postingStatus, boolean fullyDepreciated,
        LocalDateTime createdAt, LocalDateTime updatedAt
    ) {
        return new FixedAsset(
            assetId, command.tenantCode(), assetCode, command.assetName(), command.categoryCode(), command.specification(),
            command.manufacturer(), command.factoryNumber(), command.purchaseDate(), command.capitalizationDate(),
            command.originalValue(), command.taxAmount(), command.freightAmount(), command.installationAmount(),
            validated.capitalizationValue(), accumulatedDepreciation, validated.method(), validated.usefulYears(),
            validated.residualRate(), validated.residualValue(), command.totalWorkload(), command.autoDepreciationEnabled(), command.custodianUserId(), command.location(), command.status(),
            postingStatus, fullyDepreciated, validated.dimensions().values(), command.remark(), createdAt, updatedAt,
            null, null, null, validated.costBasis(), validated.dimensions().bindings()
        );
    }

    private String nextAssetCode(AssetBusinessScope scope, String tenantCode) {
        int next = repository.findByTenant(scope, tenantCode).size() + 1;
        return "FA-" + LocalDate.now().getYear() + "-" + String.format("%04d", next);
    }

    private boolean hasFinancialChange(FixedAsset current, FixedAssetCommand command, Validated validated) {
        return !current.categoryCode().equals(command.categoryCode())
            || !current.capitalizationDate().equals(command.capitalizationDate())
            || hasCostChange(current, command)
            || !Objects.equals(current.depreciationMethod(), validated.method())
            || current.defaultUsefulYears() != validated.usefulYears()
            || !sameAmount(current.residualRate(), validated.residualRate())
            || !sameAmount(current.totalWorkload(), command.totalWorkload())
            || !Objects.equals(current.autoDepreciationEnabled(), command.autoDepreciationEnabled())
            || !Objects.equals(current.dimensions(), validated.dimensions().values())
            || !current.dimensionBindings().equals(validated.dimensions().bindings());
    }

    private static boolean hasCostChange(FixedAsset current, FixedAssetCommand command) {
        return !sameAmount(current.originalValue(), command.originalValue())
            || !sameAmount(current.taxAmount(), command.taxAmount())
            || !sameAmount(current.freightAmount(), command.freightAmount())
            || !sameAmount(current.installationAmount(), command.installationAmount())
            || command.capitalizableTaxAmount() != null && !sameAmount(current.capitalizableTaxAmount(), command.capitalizableTaxAmount())
            || command.deductibleTaxAmount() != null && !sameAmount(current.deductibleTaxAmount(), command.deductibleTaxAmount())
            || command.otherCapitalizableAmount() != null && !sameAmount(current.otherCapitalizableAmount(), command.otherCapitalizableAmount());
    }

    private static boolean sameAmount(BigDecimal left, BigDecimal right) {
        return left == right || (left != null && right != null && left.compareTo(right) == 0);
    }

    private FixedAsset requireAsset(AssetBusinessScope scope, String tenantCode, long assetId) {
        FixedAsset asset = repository.findById(scope, tenantCode, assetId)
            .orElseThrow(() -> new BusinessException(4615, "资产卡片不存在", HttpStatus.NOT_FOUND));
        if (!asset.tenantCode().equals(tenantCode)) {
            throw new BusinessException(4616, "不能访问其他企业的资产卡片", HttpStatus.FORBIDDEN);
        }
        return asset;
    }

    private void requirePositive(BigDecimal value, String message) {
        if (value == null || value.compareTo(BigDecimal.ZERO) <= 0) throw badRequest(4617, message);
    }

    private void requireNonNegative(BigDecimal value, String message) {
        if (value.compareTo(BigDecimal.ZERO) < 0) throw badRequest(4618, message);
    }

    private void requireEnteredAmount(BigDecimal value, BigDecimal saved, String field) {
        if (sameAmount(value, saved)) return;
        if (value.stripTrailingZeros().scale() > 2) {
            throw badRequest(4618, field + "最多保留两位有效小数");
        }
        requireCardAmountCapacity(value, field);
    }

    private void requireCardAmountCapacity(BigDecimal value, String field) {
        if (value.compareTo(MAX_CARD_AMOUNT) > 0) {
            throw badRequest(4618, field + "超出可保存的金额范围");
        }
    }

    private void ensurePeriodWritable(AssetBusinessScope scope, String tenantCode, LocalDate date, String actionName) {
        if (periodService != null) {
            if (scope == null) {
                periodService.ensureAccountingMutationAllowed(tenantCode, date.getYear(), date.getMonthValue(), actionName);
            } else {
                periodService.ensureAccountingMutationAllowed(scope, date.getYear(), date.getMonthValue(), actionName);
            }
        }
    }

    private void guardTenant(String tenantCode) {
        if (lifecycleWriteGuard != null) {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }

    private AssetBusinessScope assetScope(String tenantCode, AssetBusinessAction action) {
        if (routes == null) return null;
        if (action == AssetBusinessAction.ASSET_VIEW || action == AssetBusinessAction.DIMENSION_CONFIG_VIEW
            || action == AssetBusinessAction.ASSET_DELETE_PREFLIGHT) {
            return routes.currentAssetBusiness(tenantCode, action);
        }
        var route = routes.currentExclusiveWrite();
        if (!tenantCode.equals(route.getTenantCode())) {
            throw new TenantLifecycleFenceException("固定资产写入企业与当前身份不一致");
        }
        return routes.currentAssetBusiness(route, action);
    }

    private FixedAssetMapper requireFixedAssetMapper() {
        if (fixedAssetMapper == null) {
            throw new IllegalStateException("固定资产业务链接固定表Mapper未装配");
        }
        return fixedAssetMapper;
    }

    private BusinessException badRequest(int code, String message) {
        return new BusinessException(code, message, HttpStatus.BAD_REQUEST);
    }

    private FixedAsset saveCard(AssetBusinessScope scope, FixedAsset expected) {
        return requireWrittenCard(scope, expected, repository.save(scope, expected));
    }

    private FixedAsset requireWrittenCard(AssetBusinessScope scope, FixedAsset expected, FixedAsset saved) {
        if (scope == null) return saved;
        if (saved == null || saved.assetId() <= 0 || (expected.assetId() > 0 && expected.assetId() != saved.assetId())) {
            throw invalidCardWrite();
        }
        FixedAsset written = repository.findById(scope, expected.tenantCode(), saved.assetId())
            .orElseThrow(FixedAssetService::invalidCardWrite);
        if (!canonicalCard(expected, saved.assetId()).equals(written)) throw invalidCardWrite();
        return written;
    }

    private static FixedAsset canonicalCard(FixedAsset asset, long id) {
        return FixedAssetPersistenceRow.from(asset).withId(id).toAsset(asset.tenantCode(), asset.dimensionsOrEmpty(),
            asset.dimensionBindings());
    }

    private static TenantLifecycleFenceException invalidCardWrite() {
        return new TenantLifecycleFenceException("固定资产卡片写入与实际读回不一致");
    }

    private BusinessVoucherLink findPostingLink(AssetBusinessScope scope, String tenantCode, long assetId) {
        if (linkService == null) return null;
        return (scope == null ? linkService.find(tenantCode, POSTING_BUSINESS, assetId, POSTING_ACTION)
            : linkService.find(scope, POSTING_BUSINESS, assetId, POSTING_ACTION)).orElse(null);
    }

    private static BusinessVoucherLink requireChangedPostingLink(BusinessVoucherLink before, BusinessVoucherLink after) {
        if (after == null || after.linkId() != before.linkId() || after.voucherId() != before.voucherId()
            || after.businessRevision() != before.businessRevision() + 1 || after.voucherRevision() != before.voucherRevision()
            || !Objects.equals(before.linkStatus(), after.linkStatus()) || !"DIFFERENT".equals(after.differenceStatus())) {
            throw new TenantLifecycleFenceException("资产关联凭证差异状态未确认");
        }
        return after;
    }

    private TenantAssetFundBusinessAudit requireModuleAudit() {
        if (moduleAudit == null) throw new IllegalStateException("资产企业审计写入器未装配");
        return moduleAudit;
    }

    private TenantBusinessAuditWriter.Context beginCardAudit(AssetBusinessScope scope, String action, long assetId) {
        return scope == null ? null : requireModuleAudit().beginAsset(scope, action, CARD_TARGET, Long.toString(assetId));
    }

    /** 卡片新增和删除分别采用实际读回及删除核验确认的稳定编号。 */
    public static final class CardAuditProof {
        private final AssetBusinessScope sourceScope;
        private final String targetCode;
        private final String snapshot;
        private final boolean created;
        private boolean claimed;

        private CardAuditProof(AssetBusinessScope scope, FixedAsset card, long verifiedId, boolean created) {
            scope.checkCurrentAction();
            if (verifiedId <= 0 || verifiedId != card.assetId() || !scope.getTenantCode().equals(card.tenantCode())) {
                throw invalidCardWrite();
            }
            this.sourceScope = scope;
            this.targetCode = Long.toString(verifiedId);
            this.snapshot = cardAuditSnapshot(card, null, null);
            this.created = created;
        }

        public AssetBusinessScope sourceScope() { return sourceScope; }

        public boolean isCreation() { return created; }

        public String beforeSnapshot() { return created ? "{}" : snapshot; }

        public String afterSnapshot() { return created ? snapshot : "{}"; }

        public boolean matches(String actionType, String targetType, String targetCode) {
            String expectedAction = created ? CARD_CREATE_ACTION : CARD_DELETE_ACTION;
            return expectedAction.equals(actionType) && CARD_TARGET.equals(targetType) && this.targetCode.equals(targetCode);
        }

        public AuditEventIdentity claimAuditSource() {
            if (claimed) throw new TenantLifecycleFenceException("资产卡片审计来源已使用");
            sourceScope.checkCurrentAction();
            claimed = true;
            String namespace = created ? "asset.card-created.v1" : "asset.card-deleted.v1";
            return new AuditEventIdentity(namespace, targetCode, null);
        }
    }

    private CardCreationAudit reserveCardCreationAudit() {
        requireModuleAudit();
        var pending = new CardCreationAudit();
        TransactionSynchronizationManager.registerSynchronization(pending);
        return pending;
    }

    private static final class CardCreationAudit implements TransactionSynchronization {
        private boolean appended;

        @Override public void beforeCommit(boolean readOnly) {
            if (readOnly || !appended) throw new TenantLifecycleFenceException("固定资产卡片新增未完成成功审计");
        }
    }

    private void recordLegacyAudit(String action, String tenantCode, long assetId, Object before, Object after) {
        if (auditService != null) auditService.record(tenantCode, action, "固定资产", Long.toString(assetId), before, after);
    }

    private static String cardAuditSnapshot(FixedAsset asset, BusinessVoucherLink link, FixedAsset before) {
        var facts = AUDIT_JSON.createObjectNode().put("assetId", Long.toString(asset.assetId()))
            .put("assetCode", asset.assetCode()).put("assetName", asset.assetName()).put("categoryCode", asset.categoryCode())
            .put("purchaseDate", Objects.toString(asset.purchaseDate(), null))
            .put("capitalizationDate", Objects.toString(asset.capitalizationDate(), null))
            .put("status", asset.status()).put("postingStatus", asset.postingStatus())
            .put("originalValue", asset.originalValue()).put("taxAmount", asset.taxAmount())
            .put("capitalizableTaxAmount", asset.capitalizableTaxAmount()).put("deductibleTaxAmount", asset.deductibleTaxAmount())
            .put("otherCapitalizableAmount", asset.otherCapitalizableAmount())
            .put("freightAmount", asset.freightAmount()).put("installationAmount", asset.installationAmount())
            .put("capitalizationValue", asset.capitalizationValue()).put("accumulatedDepreciation", asset.accumulatedDepreciation())
            .put("depreciationMethod", asset.depreciationMethod()).put("defaultUsefulYears", asset.defaultUsefulYears())
            .put("residualRate", asset.residualRate()).put("residualValue", asset.residualValue())
            .put("totalWorkload", asset.totalWorkload()).put("autoDepreciationEnabled", asset.autoDepreciationEnabled())
            .put("fullyDepreciated", asset.fullyDepreciated());
        facts.set("dimensions", AUDIT_JSON.valueToTree(asset.dimensions()));
        var dimensions = facts.putObject("dimensionValueIds");
        asset.dimensionBindings().forEach((code, binding) -> dimensions.put(code, Long.toString(binding.valueId())));
        if (asset.custodianUserId() != null) facts.put("custodianUserId", Long.toString(asset.custodianUserId()));
        if (link != null) {
            facts.put("voucherId", Long.toString(link.voucherId())).put("linkStatus", link.linkStatus())
                .put("differenceStatus", link.differenceStatus()).put("businessRevision", Long.toString(link.businessRevision()))
                .put("voucherRevision", Long.toString(link.voucherRevision()));
        }
        if (before != null) {
            facts.put("specificationChanged", !Objects.equals(before.specification(), asset.specification()))
                .put("manufacturerChanged", !Objects.equals(before.manufacturer(), asset.manufacturer()))
                .put("factoryNumberChanged", !Objects.equals(before.factoryNumber(), asset.factoryNumber()))
                .put("locationChanged", !Objects.equals(before.location(), asset.location()))
                .put("remarkChanged", !Objects.equals(before.remark(), asset.remark()));
        }
        return facts.toString();
    }

    private record Validated(String method, int usefulYears, BigDecimal residualRate, BigDecimal capitalizationValue,
        BigDecimal residualValue, CardDimensions dimensions, JsonNode costBasis) {
    }

    private record CardDimensions(Map<String, String> values, Map<String, FixedAssetDimensionBinding> bindings) {}

    private record CostAmounts(BigDecimal cost, BigDecimal residual, JsonNode basis) {}
}
