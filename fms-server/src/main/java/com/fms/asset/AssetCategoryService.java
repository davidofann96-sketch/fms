package com.fms.asset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.audit.AuditService;
import com.fms.audit.TenantAssetFundBusinessAudit;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.common.exception.BusinessException;
import com.fms.subject.AccountingSubjectService;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantQueryModels.InitializationComponent;
import com.fms.tenant.TenantService;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AssetBusinessAction;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.InitializationWriteScope;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class AssetCategoryService {
    private static final ObjectMapper AUDIT_JSON = new ObjectMapper();
    private static final String CREATE_ACTION = "新增资产分类";
    private static final String DELETE_ACTION = "删除资产分类";
    private static final String CATEGORY_TARGET = "固定资产分类";
    private static final Set<String> METHODS = Set.of("平均年限法", "工作量法", "双倍余额递减法", "年数总和法");
    private static final List<Preset> PRESETS = List.of(
        new Preset("BUILDING", "", "房屋建筑物", 20),
        new Preset("BUILDING_01", "BUILDING", "生产用房", 20),
        new Preset("BUILDING_02", "BUILDING", "非生产用房", 20),
        new Preset("MACHINE", "", "机器设备", 10),
        new Preset("MACHINE_01", "MACHINE", "生产设备", 10),
        new Preset("TRANSPORT", "", "运输设备", 4),
        new Preset("ELECTRONIC", "", "电子设备", 3),
        new Preset("OFFICE", "", "办公家具", 5)
    );

    private final AssetCategoryRepository repository;
    private final FixedAssetRepository fixedAssetRepository;
    private final AssetCategorySubjectValidator subjectValidator;
    private final AccountingSubjectService subjectService;
    private final AuditService auditService;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final TenantTableRouteService routes;
    private TenantAssetFundBusinessAudit moduleAudit;
    private AssetCategoryPresetService categoryPresets;

    public AssetCategoryService(AssetCategoryRepository repository, AssetCategorySubjectValidator subjectValidator) {
        this(repository, new InMemoryFixedAssetRepository(), subjectValidator, null, null, null);
    }

    public AssetCategoryService(AssetCategoryRepository repository, FixedAssetRepository fixedAssetRepository,
        AssetCategorySubjectValidator subjectValidator) {
        this(repository, fixedAssetRepository, subjectValidator, null, null, null);
    }

    public AssetCategoryService(
        AssetCategoryRepository repository,
        AssetCategorySubjectValidator subjectValidator,
        AccountingSubjectService subjectService
    ) {
        this(repository, new InMemoryFixedAssetRepository(), subjectValidator, subjectService, null, null);
    }

    public AssetCategoryService(
        AssetCategoryRepository repository,
        AssetCategorySubjectValidator subjectValidator,
        AccountingSubjectService subjectService,
        AuditService auditService
    ) {
        this(repository, new InMemoryFixedAssetRepository(), subjectValidator, subjectService, auditService, null);
    }

    public AssetCategoryService(
        AssetCategoryRepository repository,
        FixedAssetRepository fixedAssetRepository,
        AssetCategorySubjectValidator subjectValidator,
        AccountingSubjectService subjectService,
        AuditService auditService,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this(repository, fixedAssetRepository, subjectValidator, subjectService, auditService, lifecycleWriteGuard, null);
    }

    @Autowired
    public AssetCategoryService(
        AssetCategoryRepository repository,
        FixedAssetRepository fixedAssetRepository,
        AssetCategorySubjectValidator subjectValidator,
        AccountingSubjectService subjectService,
        AuditService auditService,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService routes
    ) {
        this.repository = repository;
        this.fixedAssetRepository = fixedAssetRepository;
        this.subjectValidator = subjectValidator;
        this.subjectService = subjectService;
        this.auditService = auditService;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.routes = routes;
    }

    @Autowired
    public void setModuleAudit(TenantAssetFundBusinessAudit moduleAudit) {
        this.moduleAudit = moduleAudit;
    }

    @Autowired
    public void setCategoryPresets(AssetCategoryPresetService categoryPresets) {
        this.categoryPresets = categoryPresets;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AssetCategory> initializeTenant(String tenantCode, int year) {
        try (AssetBusinessScope scope = categoryScope(tenantCode, AssetBusinessAction.CATEGORY_MANAGE)) {
            guard(tenantCode);
            return initializeTenantContents(tenantCode, year, null, scope);
        }
    }

    /** 兼容旧调用形状，但拒绝任何未持有企业创建能力的直接调用。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AssetCategory> initializeTenantForProvisioning(String tenantCode, int year) {
        throw new TenantLifecycleFenceException("企业初始化必须由持有创建能力的企业创建事务发起");
    }

    /** 仅供已持有同编码创建锁的企业创建事务复制预置分类。 */
    public List<AssetCategory> initializeTenantForProvisioning(
        TenantService.ProvisioningContext provisioningContext,
        int year
    ) {
        if (provisioningContext == null) {
            throw new TenantLifecycleFenceException("企业初始化必须由持有创建能力的企业创建事务发起");
        }
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new TenantLifecycleFenceException("企业创建事务不存在，拒绝初始化资产分类");
        }
        String tenantCode = provisioningContext.tenantCode();
        provisioningContext.requireTenantCode(tenantCode);
        return initializeTenantContents(tenantCode, year, provisioningContext);
    }

    public record ProvisionedCategories(String presetId, String sourceVersionNo, String sourceRevision,
        Map<String, String> categoryIds) {
        public ProvisionedCategories { categoryIds = Map.copyOf(categoryIds); }
    }

    /** 01使用原预留指定的组件版本，本步骤随企业创建一并提交或回滚。 */
    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public ProvisionedCategories copySelectedPresetForProvisioning(TenantService.ProvisioningContext context, int year,
        long presetId, long sourceVersionNo, long sourceRevision) {
        if (context == null || categoryPresets == null || subjectService == null || year != context.getFrozenBusinessYear()) {
            throw new TenantLifecycleFenceException("企业资产分类初始化缺少可信父事务或年度科目版本");
        }
        String tenant = context.tenantCode();
        context.requireTenantCode(tenant);
        var source = categoryPresets.lockForAdoption(presetId, sourceVersionNo, sourceRevision);
        if (!repository.findForProvisioning(context).isEmpty()) {
            throw new TenantLifecycleFenceException("本企业已有资产分类，初始化不能覆盖已有分类");
        }
        var copy = copyPublishedCategories(tenant, year, source, context, null);
        if (repository.findForProvisioning(context).size() != copy.categoryIds().size()) {
            throw new TenantLifecycleFenceException("企业资产分类初始化结果不完整");
        }
        return copy;
    }

    /** 受理时冻结方案指定的实际发布版，后续平台换版不能替换原请求的选择。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public AssetCategoryPresetService.Preset captureManualInitializationPreset(InitializationWriteScope scope,
        String templateCode) {
        scope.requireManualComponentAccess(InitializationComponent.ASSET_CATEGORIES);
        return categoryPresets.currentForAdoption(templateCode);
    }

    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public ProvisionedCategories applyManualInitializationPreset(InitializationWriteScope scope, int fiscalYear,
        AssetCategoryPresetService.Preset frozen) {
        scope.requireInitializationComponentAccess(InitializationComponent.ASSET_CATEGORIES);
        if (frozen == null || fiscalYear < 1 || fiscalYear > 9999 || subjectService == null) {
            throw new TenantLifecycleFenceException("资产分类补初始化缺少冻结版本或建账年度科目依据");
        }
        final AssetCategoryPresetService.Preset source;
        try {
            source = categoryPresets.lockForAdoption(Long.parseLong(frozen.presetId()),
                Long.parseLong(frozen.sourceVersionNo()), Long.parseLong(frozen.sourceRevision()));
        } catch (BusinessException staleSelection) {
            if (staleSelection.status() == HttpStatus.CONFLICT) scope.rejectChangedRetrySource();
            throw staleSelection;
        }
        // 同一发布身份还须与受理时的完整分类树相符，含各分类的父级、折旧年限及残值率。
        if (!AUDIT_JSON.valueToTree(source).equals(AUDIT_JSON.valueToTree(frozen))) {
            scope.rejectChangedRetrySource();
            throw new TenantLifecycleFenceException("资产分类冻结来源与实际发布版本不一致");
        }
        try (AssetBusinessScope assetScope = routes.currentManualAssetCategoryInitialization(scope)) {
            String tenant = assetScope.getTenantCode();
            Set<String> selectedCodes = new HashSet<>();
            source.definition().categories().forEach(category -> selectedCodes.add(category.categoryCode()));
            // 已有分类可能已改码。编码或预置原码相同都不能证明它属于本次采用；冲突须保留现场。
            for (AssetCategory existing : repository.findPersistedForManualInitialization(assetScope)) {
                if (selectedCodes.contains(existing.categoryCode()) || ("SYSTEM_COPY".equals(existing.sourceType())
                    && selectedCodes.contains(existing.originalCategoryCode()))) {
                    throw new TenantLifecycleFenceException("本企业已有与所选预置编码冲突的资产分类");
                }
            }
            return copyPublishedCategories(tenant, fiscalYear, source, null, assetScope);
        }
    }

    private ProvisionedCategories copyPublishedCategories(String tenant, int year, AssetCategoryPresetService.Preset source,
        TenantService.ProvisioningContext context, AssetBusinessScope assetScope) {
        Map<String, String> categoryIds = new LinkedHashMap<>();
        for (var category : source.definition().categories()) {
            var requested = new Preset(category.categoryCode(), Objects.toString(category.parentCode(), ""),
                category.categoryName(), category.defaultUsefulYears(), category.residualRate(), category.defaultMethod());
            AssetCategory saved = createPresetCopy(tenant, year, requested, context, assetScope);
            if (saved.categoryId() <= 0 || !tenant.equals(saved.tenantCode()) || !requested.code().equals(saved.categoryCode())
                || !requested.code().equals(saved.originalCategoryCode()) || !"SYSTEM_COPY".equals(saved.sourceType())
                || !requested.parentCode().equals(Objects.toString(saved.parentCode(), ""))
                || !requested.name().equals(saved.categoryName()) || requested.usefulYears() != saved.defaultUsefulYears()
                || requested.rate().compareTo(saved.residualRate()) != 0 || !requested.method().equals(saved.defaultMethod())
                || saved.level() != (requested.parentCode().isEmpty() ? 1 : 2) || !saved.enabled()
                || categoryIds.putIfAbsent(saved.categoryCode(), Long.toString(saved.categoryId())) != null) {
                throw new TenantLifecycleFenceException("企业资产分类实际副本与所选平台版本不一致");
            }
        }
        if (categoryIds.isEmpty()) {
            throw new TenantLifecycleFenceException("企业资产分类初始化结果不完整");
        }
        return new ProvisionedCategories(source.presetId(), source.sourceVersionNo(), source.sourceRevision(), categoryIds);
    }

    private List<AssetCategory> initializeTenantContents(
        String tenantCode,
        int year,
        TenantService.ProvisioningContext provisioningContext
    ) {
        return initializeTenantContents(tenantCode, year, provisioningContext, null);
    }

    private List<AssetCategory> initializeTenantContents(
        String tenantCode, int year, TenantService.ProvisioningContext provisioningContext, AssetBusinessScope scope
    ) {
        List<AssetCategory> existing = provisioningContext == null
            ? repository.findByTenant(scope, tenantCode) : repository.findForProvisioning(provisioningContext);
        if (existing.isEmpty()) {
            PRESETS.forEach(preset -> createPresetCopy(tenantCode, year, preset, provisioningContext, scope));
        }
        return provisioningContext == null
            ? repository.findByTenant(scope, tenantCode) : repository.findForProvisioning(provisioningContext);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AssetCategory> list(String tenantCode) {
        try (AssetBusinessScope scope = categoryScope(tenantCode, AssetBusinessAction.CATEGORY_VIEW)) {
            return repository.findByTenant(scope, tenantCode);
        }
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY,
        isolation = Isolation.READ_COMMITTED)
    public Optional<AssetCategory> findForAssetBusiness(AssetBusinessScope scope, String categoryCode) {
        if (scope == null) throw new TenantLifecycleFenceException("资产分类读取必须使用当前资产操作范围");
        scope.checkCurrentAction();
        return repository.findByTenantAndCode(scope, scope.getTenantCode(), categoryCode);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssetCategory detail(String tenantCode, String categoryCode) {
        try (AssetBusinessScope scope = categoryScope(tenantCode, AssetBusinessAction.CATEGORY_VIEW)) {
            return repository.findByTenantAndCode(scope, tenantCode, categoryCode)
                .orElseThrow(() -> new BusinessException(4508, "资产分类不存在", HttpStatus.NOT_FOUND));
        }
    }

    public record CategoryImpact(String categoryCode, String categoryName, boolean enabled, List<ChildCategory> children,
        long cards, long inventoryScopes, long inventoryItems, boolean canDelete, LocalDateTime updatedAt, String expectedImpact) {}

    public record ChildCategory(String categoryCode, String categoryName, boolean enabled) {}

    public record BatchStatusPrecheck(boolean canSubmit, String expectedImpact, List<BatchStatusImpact> items) {}

    public record BatchStatusImpact(String categoryCode, String categoryId, Boolean currentEnabled,
        boolean targetEnabled, CategoryImpact impact, String reason) {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BatchStatusPrecheck precheckBatchStatus(AssetCategoryBatchPrecheckRequest request) {
        var seen = new HashSet<String>();
        for (String code : request.categoryCodes()) {
            if (code == null || code.isBlank() || !seen.add(code)) {
                throw badRequest(4509, "请选择不同的有效资产分类");
            }
            try {
                AssetCategoryPersistenceRow.code(code);
            } catch (IllegalArgumentException invalid) {
                throw badRequest(4509, "资产分类编码无效");
            }
        }
        if (seen.isEmpty()) throw badRequest(4509, "请选择资产分类");
        String tenantCode = request.tenantCode();
        try (AssetBusinessScope scope = categoryScope(tenantCode, AssetBusinessAction.CATEGORY_IMPACT)) {
            if (scope == null) throw new TenantLifecycleFenceException("缺少资产分类引用读取能力");
            var all = repository.findByTenant(scope, tenantCode);
            var byCode = new HashMap<String, AssetCategory>();
            var byParent = new HashMap<String, List<AssetCategory>>();
            for (AssetCategory category : all) {
                if (category.categoryId() <= 0 || byCode.putIfAbsent(category.categoryCode(), category) != null) {
                    throw new TenantLifecycleFenceException("资产分类稳定标识无法核实");
                }
                if (category.parentCode() != null && !category.parentCode().isEmpty()) {
                    byParent.computeIfAbsent(category.parentCode(), ignored -> new ArrayList<>()).add(category);
                }
            }
            var items = new ArrayList<BatchStatusImpact>();
            boolean complete = true;
            for (String code : request.categoryCodes()) {
                var category = byCode.get(code);
                if (category == null) {
                    items.add(new BatchStatusImpact(code, null, null, request.enabled(), null, "分类不存在或当前不可用"));
                    complete = false;
                } else {
                    var impact = readImpact(scope, category, byParent.getOrDefault(code, List.of()));
                    items.add(new BatchStatusImpact(code, Long.toString(category.categoryId()),
                        category.enabled(), request.enabled(), impact, null));
                }
            }
            String expectedImpact = complete ? batchImpactDigest(scope.categoryImpactTenantId(), request.enabled(), items) : null;
            return new BatchStatusPrecheck(complete, expectedImpact, List.copyOf(items));
        }
    }

    private static String batchImpactDigest(long tenantId, boolean enabled, List<BatchStatusImpact> items) {
        var snapshot = AUDIT_JSON.createObjectNode().put("tenantId", Long.toString(tenantId)).put("enabled", enabled);
        var targets = snapshot.putArray("targets");
        for (BatchStatusImpact item : items) {
            targets.addObject().put("categoryId", item.categoryId()).put("expectedImpact", item.impact().expectedImpact());
        }
        return impactDigest(snapshot);
    }

    boolean hasBatchTargets(AssetBusinessScope scope, List<String> ids) {
        var currentIds = new HashSet<String>();
        for (var category : repository.findByTenant(scope, scope.getTenantCode())) {
            currentIds.add(Long.toString(category.categoryId()));
        }
        return currentIds.containsAll(ids);
    }

    List<AssetCategoryStatusReceipts.Item> applyBatchStatus(AssetBusinessScope scope, List<String> ids,
        boolean enabled, String expectedImpact) {
        scope.requireFullCategoryImpactScope();
        String tenantCode = scope.getTenantCode();
        var byId = new HashMap<String, AssetCategory>();
        var byParent = new HashMap<String, List<AssetCategory>>();
        for (var category : repository.findByTenant(scope, tenantCode)) {
            if (category.categoryId() <= 0 || byId.putIfAbsent(Long.toString(category.categoryId()), category) != null) {
                throw new TenantLifecycleFenceException("资产分类稳定标识无法核实");
            }
            if (category.parentCode() != null && !category.parentCode().isEmpty()) {
                byParent.computeIfAbsent(category.parentCode(), ignored -> new ArrayList<>()).add(category);
            }
        }
        var current = new ArrayList<AssetCategory>();
        var impacts = new ArrayList<BatchStatusImpact>();
        for (String id : ids) {
            var category = byId.get(id);
            if (category == null) throw batchImpactConflict();
            var impact = readImpact(scope, category, byParent.getOrDefault(category.categoryCode(), List.of()));
            current.add(category);
            impacts.add(new BatchStatusImpact(category.categoryCode(), id, category.enabled(), enabled, impact, null));
        }
        if (!expectedImpact.equals(batchImpactDigest(scope.categoryImpactTenantId(), enabled, impacts))) {
            throw batchImpactConflict();
        }
        var results = new ArrayList<AssetCategoryStatusReceipts.Item>();
        for (var category : current) {
            boolean changed = category.enabled() != enabled;
            var saved = changed ? saveCategoryStatus(scope, category, enabled) : category;
            results.add(new AssetCategoryStatusReceipts.Item(Long.toString(saved.categoryId()), saved.enabled(), changed));
        }
        return List.copyOf(results);
    }

    private static BusinessException batchImpactConflict() {
        return new BusinessException(4509, "资产分类或引用已变化，请重新查看影响并确认", HttpStatus.CONFLICT);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CategoryImpact impact(String tenantCode, String categoryCode) {
        try (AssetBusinessScope scope = categoryScope(tenantCode, AssetBusinessAction.CATEGORY_IMPACT)) {
            if (scope == null) throw new TenantLifecycleFenceException("缺少资产分类引用读取能力");
            return readImpact(scope, requireCategory(scope, tenantCode, categoryCode));
        }
    }

    private CategoryImpact readImpact(AssetBusinessScope scope, AssetCategory current) {
        var children = repository.findByTenant(scope, current.tenantCode()).stream()
            .filter(item -> current.categoryCode().equals(item.parentCode())).toList();
        return readImpact(scope, current, children);
    }

    private CategoryImpact readImpact(AssetBusinessScope scope, AssetCategory current, List<AssetCategory> directChildren) {
        String tenantCode = current.tenantCode();
        String categoryCode = current.categoryCode();
        var childRows = directChildren.stream().sorted(Comparator.comparing(AssetCategory::categoryCode)).toList();
        var children = childRows.stream()
            .map(item -> new ChildCategory(item.categoryCode(), item.categoryName(), item.enabled())).toList();
        var references = repository.countReferences(scope, tenantCode, categoryCode);
        var snapshot = impactCategoryFacts(current).put("tenantCode", tenantCode);
        snapshot.put("cards", references.cards());
        snapshot.put("inventoryScopes", references.inventoryScopes());
        snapshot.put("inventoryItems", references.inventoryItems());
        var childFacts = snapshot.putArray("children");
        childRows.forEach(child -> childFacts.add(impactCategoryFacts(child)));
        return new CategoryImpact(categoryCode, current.categoryName(), current.enabled(), children,
            references.cards(), references.inventoryScopes(), references.inventoryItems(),
            children.isEmpty() && !references.hasReferences(), current.updatedAt(), impactDigest(snapshot));
    }

    private static ObjectNode impactCategoryFacts(AssetCategory category) {
        return categoryFacts(category).put("categoryId", Long.toString(category.categoryId()))
            .put("updatedAt", Objects.toString(category.updatedAt(), null));
    }

    static String impactDigest(ObjectNode snapshot) {
        try {
            byte[] bytes = snapshot.toString().getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("缺少 SHA-256 摘要算法", missing);
        }
    }

    private CategoryImpact requireCurrentImpact(AssetBusinessScope scope, AssetCategory current, String expectedImpact) {
        if (expectedImpact == null || !expectedImpact.matches("[0-9a-f]{64}")) {
            throw badRequest(4509, "请先查看资产分类影响再提交");
        }
        scope.requireFullCategoryImpactScope();
        var impact = readImpact(scope, current);
        if (!expectedImpact.equals(impact.expectedImpact())) {
            throw new BusinessException(4509, "资产分类或引用已变化，请重新查看影响并确认", HttpStatus.CONFLICT);
        }
        return impact;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssetCategory create(AssetCategoryCommand command) {
        try (AssetBusinessScope scope = categoryScope(command.tenantCode(), AssetBusinessAction.CATEGORY_MANAGE)) {
            guard(command.tenantCode());
            if (repository.findByTenantAndCode(scope, command.tenantCode(), command.categoryCode()).isPresent()) {
                throw badRequest(4501, "分类编码已存在");
            }
            int level = validate(command, null, scope);
            LocalDateTime now = LocalDateTime.now();
            var pending = scope == null ? null : reserveCategoryCreationAudit();
            AssetCategory expected = new AssetCategory(
                repository.nextId(), command.tenantCode(), command.categoryCode(), command.parentCode(), command.categoryName(), level,
                command.defaultUsefulYears(), command.residualRate(), command.defaultMethod(), command.assetSubjectCode(),
                command.accumulatedDepreciationSubjectCode(), command.impairmentSubjectCode(), command.enabled(), "CUSTOM", "", now, now
            );
            AssetCategoryRepository.Creation created = repository.saveNew(scope, expected);
            AssetCategory saved = requireSavedCategory(scope, expected, created.category());
            markSubjectReferences(command, scope, null);
            if (pending == null) {
                recordLegacyAudit(CREATE_ACTION, command.tenantCode(), saved.categoryCode(), "-", saved);
            } else {
                var audit = beginCategoryAudit(scope, CREATE_ACTION, saved.categoryId());
                if (created.databaseGeneratedId() == null) {
                    audit.appendSuccess("{}", categoryAuditSnapshot(saved));
                } else {
                    audit.appendAssetCategoryChange(new CategoryAuditProof(scope, saved, created.databaseGeneratedId(), true));
                }
                pending.appended = true;
            }
            return saved;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssetCategory update(String tenantCode, String categoryCode, AssetCategoryCommand command) {
        return update(tenantCode, categoryCode, command, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssetCategory update(String tenantCode, String categoryCode, AssetCategoryCommand command, String expectedImpact) {
        try (AssetBusinessScope scope = categoryScope(tenantCode, AssetBusinessAction.CATEGORY_MANAGE)) {
            guard(tenantCode);
            AssetCategory current = requireCategory(scope, tenantCode, categoryCode);
            if (!tenantCode.equals(command.tenantCode())) {
                throw new TenantLifecycleFenceException("资产分类的请求企业与当前目标不一致");
            }
            boolean rename = !categoryCode.equals(command.categoryCode());
            boolean move = !Objects.toString(current.parentCode(), "").equals(command.parentCode());
            boolean changeImpairmentSubject = !Objects.toString(current.impairmentSubjectCode(), "").equals(command.impairmentSubjectCode());
            if (scope != null && (rename || move || changeImpairmentSubject || categoryDefaultsChanged(current, command)
                || current.enabled() != command.enabled() || expectedImpact != null)) {
                requireCurrentImpact(scope, current, expectedImpact);
            }
            var children = rename || move ? categoryIdentityChangeChildren(scope, current, command, rename)
                : List.<AssetCategory>of();
            int level = validate(command, null, scope);
            LocalDateTime now = LocalDateTime.now();
            AssetCategory expected = new AssetCategory(
                current.categoryId(), tenantCode, command.categoryCode(), move ? command.parentCode() : current.parentCode(),
                command.categoryName(), level,
                command.defaultUsefulYears(), command.residualRate(), command.defaultMethod(), command.assetSubjectCode(),
                command.accumulatedDepreciationSubjectCode(),
                changeImpairmentSubject ? command.impairmentSubjectCode() : current.impairmentSubjectCode(), command.enabled(),
                current.sourceType(), current.originalCategoryCode(), current.createdAt(), now
            );
            if (scope != null && categoryFacts(current).equals(categoryFacts(expected))) {
                markSubjectReferences(command, scope, null);
                return current;
            }
            var audit = beginCategoryAudit(scope, "编辑资产分类", current.categoryId());
            AssetCategory saved = requireSavedCategory(scope, expected, repository.replace(scope, current, expected));
            if (rename) {
                for (var child : children) {
                    String action = "编辑资产分类";
                    var childAudit = beginCategoryAudit(scope, action, child.categoryId());
                    var updatedChild = new AssetCategory(child.categoryId(), tenantCode, child.categoryCode(),
                        saved.categoryCode(), child.categoryName(), child.level(), child.defaultUsefulYears(),
                        child.residualRate(), child.defaultMethod(), child.assetSubjectCode(),
                        child.accumulatedDepreciationSubjectCode(), child.impairmentSubjectCode(), child.enabled(),
                        child.sourceType(), child.originalCategoryCode(), child.createdAt(), now);
                    appendCategoryAudit(childAudit, action, child, saveCategory(scope, updatedChild));
                }
            }
            markSubjectReferences(command, scope, null);
            appendCategoryAudit(audit, "编辑资产分类", current, saved);
            return saved;
        }
    }

    private static boolean categoryDefaultsChanged(AssetCategory current, AssetCategoryCommand command) {
        BigDecimal oldRate = current.residualRate();
        BigDecimal newRate = command.residualRate();
        boolean sameRate = oldRate == newRate || oldRate != null && newRate != null && oldRate.compareTo(newRate) == 0;
        return current.defaultUsefulYears() != command.defaultUsefulYears() || !sameRate
            || !Objects.equals(current.defaultMethod(), command.defaultMethod())
            || !Objects.equals(current.assetSubjectCode(), command.assetSubjectCode())
            || !Objects.equals(current.accumulatedDepreciationSubjectCode(), command.accumulatedDepreciationSubjectCode());
    }

    private List<AssetCategory> categoryIdentityChangeChildren(AssetBusinessScope scope, AssetCategory current,
            AssetCategoryCommand command, boolean rename) {
        String tenant = current.tenantCode();
        if (current.categoryCode().equals(command.parentCode()) || command.categoryCode().equals(command.parentCode())) {
            throw badRequest(4506, "资产分类不能以自身为上级");
        }
        if (rename && repository.findByTenantAndCode(scope, tenant, command.categoryCode()).isPresent()) {
            throw badRequest(4501, "分类编码已存在");
        }
        var categories = repository.findByTenant(scope, tenant);
        var children = categories.stream().filter(item -> current.categoryCode().equals(item.parentCode())).toList();
        if (children.stream().anyMatch(child -> child.level() != 2)
            || !children.isEmpty() && (current.level() != 1 || !command.parentCode().isBlank())) {
            throw badRequest(4506, "带下级的分类必须保持在一级");
        }
        if (isCategoryReferenced(scope, tenant, current.categoryCode())
            || children.stream().anyMatch(child -> isCategoryReferenced(scope, tenant, child.categoryCode()))) {
            throw new BusinessException(4502, "本分类或下级分类已有资产引用，不能改码或移动", HttpStatus.CONFLICT);
        }
        return children;
    }

    private boolean isCategoryReferenced(AssetBusinessScope scope, String tenantCode, String categoryCode) {
        return repository.isReferenced(scope, tenantCode, categoryCode)
            || scope == null && fixedAssetRepository.findByTenant(tenantCode).stream()
                .anyMatch(asset -> categoryCode.equals(asset.categoryCode()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssetCategory changeStatus(String tenantCode, String categoryCode, boolean enabled) {
        return changeStatus(tenantCode, categoryCode, enabled, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssetCategory changeStatus(String tenantCode, String categoryCode, boolean enabled, String expectedImpact) {
        try (AssetBusinessScope scope = categoryScope(tenantCode, AssetBusinessAction.CATEGORY_MANAGE)) {
            guard(tenantCode);
            AssetCategory current = requireCategory(scope, tenantCode, categoryCode);
            if (scope != null) {
                requireCurrentImpact(scope, current, expectedImpact);
                if (current.enabled() == enabled) return current;
            }
            return saveCategoryStatus(scope, current, enabled);
        }
    }

    private AssetCategory saveCategoryStatus(AssetBusinessScope scope, AssetCategory current, boolean enabled) {
        String action = enabled ? "启用资产分类" : "停用资产分类";
        var audit = beginCategoryAudit(scope, action, current.categoryId());
        AssetCategory saved = saveCategory(scope, new AssetCategory(
            current.categoryId(), current.tenantCode(), current.categoryCode(), current.parentCode(), current.categoryName(), current.level(),
            current.defaultUsefulYears(), current.residualRate(), current.defaultMethod(), current.assetSubjectCode(),
            current.accumulatedDepreciationSubjectCode(), current.impairmentSubjectCode(), enabled, current.sourceType(),
            current.originalCategoryCode(), current.createdAt(), LocalDateTime.now()
        ));
        appendCategoryAudit(audit, action, current, saved);
        return saved;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(String tenantCode, String categoryCode) {
        delete(tenantCode, categoryCode, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(String tenantCode, String categoryCode, String expectedImpact) {
        try (AssetBusinessScope scope = categoryScope(tenantCode, AssetBusinessAction.CATEGORY_MANAGE)) {
            guard(tenantCode);
            AssetCategory current = requireCategory(scope, tenantCode, categoryCode);
            var impact = scope == null ? null : requireCurrentImpact(scope, current, expectedImpact);
            boolean hasChildren = impact == null
                ? repository.findByTenant(scope, tenantCode).stream().anyMatch(item -> categoryCode.equals(item.parentCode()))
                : !impact.children().isEmpty();
            if (hasChildren) {
                throw badRequest(4503, "存在下级分类，不能删除");
            }
            if (impact == null ? isCategoryReferenced(scope, tenantCode, categoryCode) : !impact.canDelete()) {
                throw badRequest(4504, "分类已有资产卡片或盘点引用，不能删除");
            }
            var audit = beginCategoryAudit(scope, DELETE_ACTION, current.categoryId());
            repository.delete(scope, tenantCode, categoryCode);
            if (scope != null && repository.findByTenantAndCode(scope, tenantCode, categoryCode).isPresent()) {
                throw new TenantLifecycleFenceException("资产分类删除后仍存在目标行");
            }
            if (scope == null) {
                appendCategoryAudit(null, DELETE_ACTION, current, null);
            } else {
                audit.appendAssetCategoryChange(new CategoryAuditProof(scope, current, current.categoryId(), false));
            }
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void markReferenced(String tenantCode, String categoryCode) {
        try (AssetBusinessScope scope = categoryScope(tenantCode, AssetBusinessAction.ASSET_MANAGE)) {
            guard(tenantCode);
            requireCategory(scope, tenantCode, categoryCode);
            repository.markReferenced(scope, tenantCode, categoryCode);
        }
    }

    private int validate(AssetCategoryCommand command, TenantService.ProvisioningContext provisioningContext, AssetBusinessScope scope) {
        if (!METHODS.contains(command.defaultMethod())) {
            throw badRequest(4505, "折旧方法不正确");
        }
        int level = 1;
        if (!command.parentCode().isBlank()) {
            AssetCategory parent = provisioningContext == null
                ? requireCategory(scope, command.tenantCode(), command.parentCode())
                : repository.findForProvisioning(provisioningContext).stream()
                    .filter(item -> item.categoryCode().equals(command.parentCode())).findFirst()
                    .orElseThrow(() -> new BusinessException(4508, "资产分类不存在", HttpStatus.NOT_FOUND));
            if (parent.level() != 1) {
                throw badRequest(4506, "资产分类最多支持二级");
            }
            level = 2;
        }
        validateSubject(provisioningContext, scope, command.tenantCode(), command.year(), command.assetSubjectCode());
        validateSubject(
            provisioningContext,
            scope,
            command.tenantCode(),
            command.year(),
            command.accumulatedDepreciationSubjectCode()
        );
        if (!command.impairmentSubjectCode().isBlank()) {
            validateSubject(provisioningContext, scope, command.tenantCode(), command.year(), command.impairmentSubjectCode());
        }
        return level;
    }

    private void validateSubject(
        TenantService.ProvisioningContext provisioningContext,
        AssetBusinessScope scope,
        String tenantCode,
        int year,
        String subjectCode
    ) {
        boolean valid = provisioningContext == null
            ? subjectValidator.isEnabledLeafAssetSubject(scope, tenantCode, year, subjectCode)
            : subjectValidator.isEnabledLeafAssetSubject(provisioningContext, year, subjectCode);
        if (!valid) {
            throw badRequest(4507, "关联科目必须为末级启用资产类科目");
        }
    }

    private AssetCategory createPresetCopy(
        String tenantCode,
        int year,
        Preset preset,
        TenantService.ProvisioningContext provisioningContext,
        AssetBusinessScope scope
    ) {
        boolean impairmentSubjectAvailable = provisioningContext == null
            ? subjectValidator.isEnabledLeafAssetSubject(scope, tenantCode, year, "1603")
            : subjectValidator.isEnabledLeafAssetSubject(provisioningContext, year, "1603");
        String impairmentSubjectCode = impairmentSubjectAvailable ? "1603" : "";
        AssetCategoryCommand command = new AssetCategoryCommand(
            tenantCode, year, preset.code(), preset.parentCode(), preset.name(), preset.usefulYears(), preset.rate(),
            preset.method(), "1601", "1602", impairmentSubjectCode, true
        );
        int level = validate(command, provisioningContext, scope);
        LocalDateTime now = LocalDateTime.now();
        AssetCategory presetCategory = new AssetCategory(
            repository.nextId(), tenantCode, preset.code(), preset.parentCode(), preset.name(), level, preset.usefulYears(),
            preset.rate(), preset.method(), "1601", "1602", impairmentSubjectCode, true, "SYSTEM_COPY", preset.code(), now, now
        );
        AssetCategory saved = provisioningContext == null ? repository.save(scope, presetCategory)
            : repository.saveForProvisioning(provisioningContext, presetCategory);
        markSubjectReferences(command, scope, provisioningContext);
        return saved;
    }

    private void markSubjectReferences(AssetCategoryCommand command, AssetBusinessScope scope,
        TenantService.ProvisioningContext provisioningContext) {
        if (subjectService == null) return;
        for (String subjectCode : List.of(command.assetSubjectCode(), command.accumulatedDepreciationSubjectCode(),
            command.impairmentSubjectCode())) {
            if (subjectCode.isBlank()) continue;
            if (provisioningContext != null) {
                subjectService.markUsedForProvisioning(provisioningContext, command.year(), subjectCode, "固定资产");
            } else if (scope != null) {
                subjectService.markUsedForAssetBusiness(scope, command.year(), subjectCode, "固定资产");
            } else {
                subjectService.markUsed(command.tenantCode(), command.year(), subjectCode, "固定资产");
            }
        }
    }

    private AssetCategory requireCategory(AssetBusinessScope scope, String tenantCode, String categoryCode) {
        return repository.findByTenantAndCode(scope, tenantCode, categoryCode)
            .orElseThrow(() -> new BusinessException(4508, "资产分类不存在", HttpStatus.NOT_FOUND));
    }

    private BusinessException badRequest(int code, String message) {
        return new BusinessException(code, message, HttpStatus.BAD_REQUEST);
    }

    private void guard(String tenantCode) {
        if (lifecycleWriteGuard != null) {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }

    private AssetBusinessScope categoryScope(String tenantCode, AssetBusinessAction action) {
        if (routes == null) return null;
        if (action == AssetBusinessAction.CATEGORY_VIEW || action == AssetBusinessAction.CATEGORY_IMPACT) {
            return routes.currentAssetBusiness(tenantCode, action);
        }
        var route = routes.currentExclusiveWrite();
        if (!tenantCode.equals(route.getTenantCode())) {
            throw new TenantLifecycleFenceException("资产分类写入企业与当前身份不一致");
        }
        return routes.currentAssetBusiness(route, action);
    }

    private AssetCategory saveCategory(AssetBusinessScope scope, AssetCategory expected) {
        return requireSavedCategory(scope, expected, repository.save(scope, expected));
    }

    private AssetCategory requireSavedCategory(AssetBusinessScope scope, AssetCategory expected, AssetCategory saved) {
        if (scope != null && (saved == null || saved.categoryId() <= 0
            || (expected.categoryId() > 0 && expected.categoryId() != saved.categoryId())
            || !expected.tenantCode().equals(saved.tenantCode())
            || !categoryFacts(expected).equals(categoryFacts(saved))
            || !Objects.equals(expected.createdAt(), saved.createdAt())
            || !Objects.equals(expected.updatedAt(), saved.updatedAt()))) {
            throw new TenantLifecycleFenceException("资产分类写入与实际读回不一致");
        }
        return saved;
    }

    private TenantAssetFundBusinessAudit requireModuleAudit() {
        if (moduleAudit == null) throw new IllegalStateException("资产企业审计写入器未装配");
        return moduleAudit;
    }

    private TenantBusinessAuditWriter.Context beginCategoryAudit(AssetBusinessScope scope, String action, long categoryId) {
        if (scope == null) return null;
        return requireModuleAudit().beginAsset(scope, action, CATEGORY_TARGET, Long.toString(categoryId));
    }

    public static final class CategoryAuditProof {
        private final AssetBusinessScope sourceScope;
        private final String targetCode;
        private final String snapshot;
        private final boolean created;
        private boolean claimed;

        private CategoryAuditProof(AssetBusinessScope scope, AssetCategory category, long verifiedId, boolean created) {
            scope.checkCurrentAction();
            if (verifiedId <= 0 || verifiedId != category.categoryId() || !scope.getTenantCode().equals(category.tenantCode())) {
                throw new TenantLifecycleFenceException("资产分类审计来源与数据库读回不一致");
            }
            this.sourceScope = scope;
            this.targetCode = Long.toString(verifiedId);
            this.snapshot = categoryAuditSnapshot(category);
            this.created = created;
        }

        public AssetBusinessScope sourceScope() { return sourceScope; }

        public String beforeSnapshot() { return created ? "{}" : snapshot; }

        public String afterSnapshot() { return created ? snapshot : "{}"; }

        public boolean matches(String actionType, String targetType, String targetCode) {
            String expectedAction = created ? CREATE_ACTION : DELETE_ACTION;
            return expectedAction.equals(actionType) && CATEGORY_TARGET.equals(targetType) && this.targetCode.equals(targetCode);
        }

        public AuditEventIdentity claimAuditSource() {
            if (claimed) throw new TenantLifecycleFenceException("资产分类审计来源已使用");
            sourceScope.checkCurrentAction();
            claimed = true;
            String namespace = created ? "asset.category-created.v1" : "asset.category-deleted.v1";
            return new AuditEventIdentity(namespace, targetCode, null);
        }
    }

    private CategoryCreationAudit reserveCategoryCreationAudit() {
        requireModuleAudit();
        var pending = new CategoryCreationAudit();
        TransactionSynchronizationManager.registerSynchronization(pending);
        return pending;
    }

    private static final class CategoryCreationAudit implements TransactionSynchronization {
        private boolean appended;

        @Override public void beforeCommit(boolean readOnly) {
            if (readOnly || !appended) throw new TenantLifecycleFenceException("资产分类新增未完成成功审计");
        }
    }

    private void appendCategoryAudit(TenantBusinessAuditWriter.Context audit, String action, AssetCategory before,
        AssetCategory after) {
        if (audit == null) {
            recordLegacyAudit(action, before.tenantCode(), before.categoryCode(), before, after == null ? "-" : after);
        } else {
            audit.appendSuccess(categoryAuditSnapshot(before), after == null ? "{}" : categoryAuditSnapshot(after));
        }
    }

    private void recordLegacyAudit(String action, String tenantCode, String categoryCode, Object before, Object after) {
        if (auditService != null) auditService.record(tenantCode, action, CATEGORY_TARGET, categoryCode, before, after);
    }

    private static String categoryAuditSnapshot(AssetCategory category) {
        return categoryFacts(category).put("categoryId", Long.toString(category.categoryId())).toString();
    }

    private static ObjectNode categoryFacts(AssetCategory category) {
        BigDecimal residualRate = category.residualRate();
        return AUDIT_JSON.createObjectNode().put("categoryCode", category.categoryCode())
            .put("categoryName", category.categoryName()).put("parentCode", category.parentCode()).put("level", category.level())
            .put("defaultUsefulYears", category.defaultUsefulYears()).put("defaultMethod", category.defaultMethod())
            .put("residualRate", residualRate == null ? null : residualRate.stripTrailingZeros())
            .put("assetSubjectCode", category.assetSubjectCode())
            .put("accumulatedDepreciationSubjectCode", category.accumulatedDepreciationSubjectCode())
            .put("impairmentSubjectCode", category.impairmentSubjectCode()).put("enabled", category.enabled())
            .put("sourceType", category.sourceType()).put("originalCategoryCode", category.originalCategoryCode());
    }

    private record Preset(String code, String parentCode, String name, int usefulYears, BigDecimal rate, String method) {
        private Preset(String code, String parentCode, String name, int usefulYears) {
            this(code, parentCode, name, usefulYears, new BigDecimal("5"), "平均年限法");
        }
    }
}
