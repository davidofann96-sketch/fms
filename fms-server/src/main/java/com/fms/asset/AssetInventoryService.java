package com.fms.asset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.AuditService;
import com.fms.audit.TenantAssetFundBusinessAudit;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.businessvoucher.BusinessVoucherLinkService;
import com.fms.businessvoucher.BusinessVoucherTemplate;
import com.fms.businessvoucher.BusinessVoucherTemplateService;
import com.fms.common.exception.BusinessException;
import com.fms.period.AccountingPeriodService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AssetBusinessAction;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.voucher.VoucherCreateRequest;
import com.fms.voucher.VoucherEntryRequest;
import com.fms.voucher.VoucherResponse;
import com.fms.voucher.VoucherService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class AssetInventoryService {
    private static final ObjectMapper AUDIT_JSON = new ObjectMapper();
    private static final String BUSINESS_MODULE = "固定资产";
    private static final String CREATE_INVENTORY_ACTION = "创建固定资产盘点";
    private static final String DIFFERENCE_VOUCHER_ACTION = "固定资产盘点差异生成凭证";
    private static final String TEMPLATE_BUSINESS_TYPE = "盘点差异";
    private static final String LINK_BUSINESS_TYPE = "固定资产-盘点差异";
    private static final String ACTION = "ASSET_INVENTORY_DIFFERENCE";
    private static final String ASSET_SUBJECT = "固定资产科目";
    private static final String ACCUMULATED_SUBJECT = "累计折旧科目";
    private static final String PENDING_SUBJECT = "待处理财产损溢科目";
    private static final String PRIOR_YEAR_SUBJECT = "以前年度损益调整科目";

    private final FixedAssetRepository assetRepository;
    private final AssetInventoryRepository inventoryRepository;
    private final BusinessVoucherTemplateService templateService;
    private final VoucherService voucherService;
    private final BusinessVoucherLinkService linkService;
    private final AuditService auditService;
    private final AccountingPeriodService periodService;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final TenantTableRouteService routes;
    private TenantAssetFundBusinessAudit moduleAudit;

    public AssetInventoryService(
        FixedAssetRepository assetRepository,
        AssetInventoryRepository inventoryRepository,
        BusinessVoucherTemplateService templateService,
        VoucherService voucherService,
        BusinessVoucherLinkService linkService,
        AuditService auditService,
        AccountingPeriodService periodService
    ) {
        this(assetRepository, inventoryRepository, templateService, voucherService, linkService, auditService,
            periodService, null, null);
    }

    public AssetInventoryService(
        FixedAssetRepository assetRepository,
        AssetInventoryRepository inventoryRepository,
        BusinessVoucherTemplateService templateService,
        VoucherService voucherService,
        BusinessVoucherLinkService linkService,
        AuditService auditService,
        AccountingPeriodService periodService,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this(assetRepository, inventoryRepository, templateService, voucherService, linkService, auditService,
            periodService, lifecycleWriteGuard, null);
    }

    @Autowired
    public AssetInventoryService(
        FixedAssetRepository assetRepository,
        AssetInventoryRepository inventoryRepository,
        BusinessVoucherTemplateService templateService,
        VoucherService voucherService,
        BusinessVoucherLinkService linkService,
        AuditService auditService,
        AccountingPeriodService periodService,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService routes
    ) {
        this.assetRepository = assetRepository;
        this.inventoryRepository = inventoryRepository;
        this.templateService = templateService;
        this.voucherService = voucherService;
        this.linkService = linkService;
        this.auditService = auditService;
        this.periodService = periodService;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.routes = routes;
    }

    @Autowired
    public void setModuleAudit(TenantAssetFundBusinessAudit moduleAudit) {
        this.moduleAudit = moduleAudit;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AssetInventoryResult> list(String tenantCode) {
        try (AssetBusinessScope scope = inventoryScope(tenantCode, AssetBusinessAction.INVENTORY_VIEW)) {
            return inventoryRepository.findByTenant(scope, tenantCode).stream()
                .map(inventory -> toResult(scope, inventory)).toList();
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssetInventoryResult detail(String tenantCode, long inventoryId) {
        try (AssetBusinessScope scope = inventoryScope(tenantCode, AssetBusinessAction.INVENTORY_VIEW)) {
            return toResult(scope, requireInventory(scope, tenantCode, inventoryId));
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssetInventoryResult create(AssetInventoryCreateRequest request) {
        try (AssetBusinessScope scope = inventoryWriteScope(request.tenantCode(), AssetBusinessAction.INVENTORY_MANAGE)) {
            LocalDateTime now = LocalDateTime.now();
            var pending = scope == null ? null : reserveInventoryCreationAudit();
            var creation = inventoryRepository.createInventory(scope, new AssetInventoryRecord(
                0,
                request.tenantCode(),
                null,
                request.inventoryName(),
                request.inventoryDate(),
                blank(request.scopeCategoryCode()),
                blank(request.scopeDepartmentCode()),
                "DRAFT",
                now,
                now
            ));
            var inventory = creation.inventory();
            long inventoryId = inventory.inventoryId();
            var audit = beginInventoryAudit(scope, CREATE_INVENTORY_ACTION, inventoryId);
            var created = assetRepository.findByTenant(scope, request.tenantCode()).stream()
                .filter(asset -> !"DISPOSED".equals(asset.status()))
                .filter(asset -> inventory.scopeCategoryCode().isBlank()
                    || inventory.scopeCategoryCode().equals(asset.categoryCode()))
                .map(asset -> inventoryRepository.createItem(scope, itemFromAsset(inventory, asset)))
                .toList();
            if (audit == null) {
                recordLegacyAudit(CREATE_INVENTORY_ACTION, request.tenantCode(), inventoryId, "-", "DRAFT");
                return toResult(scope, inventory);
            }
            var result = requireInventoryReadback(scope, inventory, itemsById(created));
            if (creation.databaseGeneratedId() == null) {
                audit.appendSuccess("{}", inventoryAuditSnapshot(result, Set.of()));
            } else {
                audit.appendAssetInventoryCreated(new InventoryCreatedAuditProof(scope, inventory, result, creation.databaseGeneratedId()));
            }
            pending.appended = true;
            return result;
        }
    }

    private InventoryCreationAudit reserveInventoryCreationAudit() {
        if (moduleAudit == null) throw new IllegalStateException("资产企业审计写入器未装配");
        var pending = new InventoryCreationAudit();
        TransactionSynchronizationManager.registerSynchronization(pending);
        return pending;
    }

    private static final class InventoryCreationAudit implements TransactionSynchronization {
        private boolean appended;

        @Override public void beforeCommit(boolean readOnly) {
            if (readOnly || !appended) throw new TenantLifecycleFenceException("资产盘点新增未完成成功审计");
        }
    }

    /** 仅由原创建事务实际取得盘点主键并核对主档及明细后签发。 */
    public static final class InventoryCreatedAuditProof {
        private final AssetBusinessScope scope;
        private final String targetCode;
        private final String afterSnapshot;
        private boolean claimed;

        private InventoryCreatedAuditProof(AssetBusinessScope scope, AssetInventoryRecord inventory,
                AssetInventoryResult result, long generatedId) {
            scope.checkCurrentAction();
            if (generatedId <= 0 || generatedId != inventory.inventoryId() || generatedId != result.inventoryId()
                || !scope.getTenantCode().equals(inventory.tenantCode())) {
                throw new TenantLifecycleFenceException("盘点新增审计来源与实际主档不一致");
            }
            this.scope = scope;
            this.targetCode = Long.toString(generatedId);
            this.afterSnapshot = inventoryAuditSnapshot(result, Set.of());
        }

        public AssetBusinessScope sourceScope() { return scope; }
        public String afterSnapshot() { return afterSnapshot; }

        public boolean matches(String action, String objectType, String objectCode) {
            return CREATE_INVENTORY_ACTION.equals(action) && BUSINESS_MODULE.equals(objectType) && targetCode.equals(objectCode);
        }

        public AuditEventIdentity claimAuditSource() {
            scope.checkCurrentAction();
            if (claimed) throw new TenantLifecycleFenceException("盘点新增审计来源已使用");
            claimed = true;
            return new AuditEventIdentity("asset.inventory-created.v1", targetCode, null);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssetInventoryResult saveItems(long inventoryId, AssetInventoryItemsRequest request) {
        try (AssetBusinessScope scope = inventoryWriteScope(request.tenantCode(), AssetBusinessAction.INVENTORY_MANAGE)) {
            AssetInventoryRecord inventory = requireInventory(scope, request.tenantCode(), inventoryId);
            ensurePeriodWritable(scope, request.tenantCode(), inventory.inventoryDate(), "录入盘点结果");
            var before = toResult(scope, inventory);
            var expected = itemsById(before.items());
            var writtenItemIds = new HashSet<Long>();
            TenantBusinessAuditWriter.Context audit = null;
            for (AssetInventoryItemCommand command : request.items()) {
                var next = command.assetId() > 0 ? updateExistingItem(expected.values(), command)
                    : createSurplusItem(inventory, command);
                if (scope != null) {
                    if (sameObservation(expected.get(next.itemId()), next)) continue;
                    if (audit == null) audit = beginInventoryAudit(scope, "录入固定资产盘点结果", inventoryId);
                }
                var written = next.itemId() == 0 ? inventoryRepository.createItem(scope, next)
                    : inventoryRepository.saveItem(scope, next);
                expected.put(written.itemId(), written);
                writtenItemIds.add(written.itemId());
            }
            if (scope != null && audit == null) {
                if ("DIFFERENCE_REPORTED".equals(inventory.status())) return before;
                audit = beginInventoryAudit(scope, "录入固定资产盘点结果", inventoryId);
            }
            AssetInventoryRecord saved = inventoryRepository.saveInventory(scope, new AssetInventoryRecord(
                inventory.inventoryId(), inventory.tenantCode(), inventory.inventoryNo(), inventory.inventoryName(),
                inventory.inventoryDate(), inventory.scopeCategoryCode(), inventory.scopeDepartmentCode(),
                "DIFFERENCE_REPORTED", inventory.createdAt(), LocalDateTime.now()
            ));
            if (audit == null) {
                recordLegacyAudit("录入固定资产盘点结果", request.tenantCode(), inventoryId, inventory.status(), saved.status());
                return toResult(scope, saved);
            }
            var result = requireInventoryReadback(scope, saved, expected);
            audit.appendSuccess(inventoryAuditSnapshot(before, writtenItemIds), inventoryAuditSnapshot(result, writtenItemIds));
            return result;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssetInventoryVoucherResult createDifferenceVoucher(AssetInventoryVoucherRequest request) {
        try (AssetBusinessScope scope = inventoryWriteScope(request.tenantCode(), AssetBusinessAction.INVENTORY_VOUCHER)) {
            AssetInventoryItem item = inventoryRepository.findItem(scope, request.tenantCode(), request.itemId())
                .orElseThrow(() -> badRequest(4670, "未找到盘点差异记录"));
            AssetInventoryRecord inventory = requireInventory(scope, request.tenantCode(), item.inventoryId());
            if (item.voucherId() > 0) {
                return new AssetInventoryVoucherResult(item.itemId(), item.voucherId(), item.voucherInternalNo(), "已生成");
            }
            String differenceType = "SURPLUS".equals(item.actualStatus()) ? "盘盈" : "盘亏";
            ensurePeriodWritable(scope, request.tenantCode(), inventory.inventoryDate(), "盘点差异生成凭证");
            BusinessVoucherTemplate template = (scope == null
                ? templateService.match(request.tenantCode(), BUSINESS_MODULE, TEMPLATE_BUSINESS_TYPE,
                    Map.of("differenceType", differenceType))
                : templateService.match(scope, BUSINESS_MODULE, TEMPLATE_BUSINESS_TYPE,
                    Map.of("differenceType", differenceType)))
                .orElseThrow(() -> badRequest(4671, "请先配置固定资产盘点差异凭证模板"));
            List<VoucherEntryRequest> entries = buildEntries(scope, template, item);
            var audit = beginInventoryAudit(scope, DIFFERENCE_VOUCHER_ACTION, item.itemId());
            VoucherResponse voucher = voucherService.create(new VoucherCreateRequest(
                request.tenantCode(),
                inventory.inventoryDate().getYear(),
                inventory.inventoryDate().getMonthValue(),
                null,
                "记",
                inventory.inventoryDate(),
                summary(item),
                BUSINESS_MODULE,
                inventory.inventoryNo(),
                entries
            ));
            AssetInventoryItem saved = inventoryRepository.saveItem(scope,
                item.withVoucher(voucher.voucherId(), voucher.internalNo()));
            if (scope == null) {
                templateService.createSnapshot(request.tenantCode(), template.templateId(), voucher.voucherId(),
                    LINK_BUSINESS_TYPE, item.itemId(), Map.of("差异类型", differenceType, "资产编码", item.assetCode()));
                linkService.create(request.tenantCode(), LINK_BUSINESS_TYPE, item.itemId(), ACTION, voucher.voucherId());
                recordLegacyAudit(DIFFERENCE_VOUCHER_ACTION, request.tenantCode(), item.itemId(), "-", "已生成");
            } else {
                templateService.createSnapshot(scope, template.templateId(), voucher.voucherId(),
                    LINK_BUSINESS_TYPE, item.itemId(), Map.of("差异类型", differenceType, "资产编码", item.assetCode()));
                linkService.create(scope, LINK_BUSINESS_TYPE, item.itemId(), ACTION, voucher.voucherId());
                var written = inventoryRepository.findItem(scope, request.tenantCode(), item.itemId()).orElse(null);
                var link = linkService.find(scope, LINK_BUSINESS_TYPE, item.itemId(), ACTION).orElse(null);
                if (!saved.equals(written) || written.voucherId() != voucher.voucherId()
                    || link == null || link.voucherId() != written.voucherId()) {
                    throw new TenantLifecycleFenceException("盘点差异凭证关联读回不一致");
                }
                saved = written;
                audit.appendAssetInventoryVoucher(new DifferenceVoucherAuditProof(scope, inventory, written, voucher),
                    inventoryItemAuditSnapshot(item), inventoryItemAuditSnapshot(written));
            }
            return new AssetInventoryVoucherResult(saved.itemId(), saved.voucherId(), saved.voucherInternalNo(), "已生成");
        }
    }

    /** 仅从已读回盘点明细及其本次新凭证签发成功审计来源。 */
    public static final class DifferenceVoucherAuditProof {
        private final AssetBusinessScope sourceScope;
        private final String targetCode;
        private final AuditEventIdentity sourceIdentity;
        private boolean claimed;

        private DifferenceVoucherAuditProof(AssetBusinessScope scope, AssetInventoryRecord inventory,
            AssetInventoryItem written, VoucherResponse voucher) {
            scope.checkCurrentAction();
            String businessNo = voucher.businessNo();
            String inventoryNo = inventory.inventoryNo() == null ? "" : inventory.inventoryNo().trim();
            if (written.itemId() <= 0 || written.voucherId() <= 0 || written.voucherId() != voucher.voucherId()
                || !scope.getTenantCode().equals(voucher.tenantCode()) || !BUSINESS_MODULE.equals(voucher.source())
                || !inventoryNo.equals(voucher.sourceNo())
                || businessNo == null || businessNo.isBlank() || businessNo.length() > 64
                || !StandardCharsets.US_ASCII.newEncoder().canEncode(businessNo)) {
                throw new TenantLifecycleFenceException("盘点差异新凭证来源不可核");
            }
            this.sourceScope = scope;
            this.targetCode = Long.toString(written.itemId());
            this.sourceIdentity = new AuditEventIdentity("asset.inventory-difference-voucher.v1", businessNo, null);
        }

        public AssetBusinessScope sourceScope() { return sourceScope; }

        public boolean matches(String actionType, String targetType, String targetCode) {
            return DIFFERENCE_VOUCHER_ACTION.equals(actionType) && BUSINESS_MODULE.equals(targetType)
                && this.targetCode.equals(targetCode);
        }

        public AuditEventIdentity claimAuditSource() {
            if (claimed) throw new TenantLifecycleFenceException("盘点差异凭证审计来源已使用");
            sourceScope.checkCurrentAction();
            claimed = true;
            return sourceIdentity;
        }
    }

    private AssetInventoryItem itemFromAsset(AssetInventoryRecord inventory, FixedAsset asset) {
        return new AssetInventoryItem(
            0,
            inventory.inventoryId(),
            inventory.tenantCode(),
            asset.assetId(),
            asset.assetCode(),
            asset.assetName(),
            asset.categoryCode(),
            asset.dimensionsOrEmpty().getOrDefault("DEPARTMENT", ""),
            asset.location(),
            "NORMAL",
            asset.dimensionsOrEmpty().getOrDefault("DEPARTMENT", ""),
            asset.location(),
            "",
            BigDecimal.ONE,
            BigDecimal.ONE,
            BigDecimal.ZERO,
            money(asset.netValue()),
            BigDecimal.ZERO,
            "",
            0,
            ""
        );
    }

    private AssetInventoryItem updateExistingItem(java.util.Collection<AssetInventoryItem> items,
        AssetInventoryItemCommand command) {
        AssetInventoryItem item = items.stream()
            .filter(found -> found.assetId() == command.assetId())
            .findFirst()
            .orElseThrow(() -> badRequest(4672, "盘点资产不在本次盘点范围内"));
        BigDecimal actualQuantity = "NORMAL".equals(command.actualStatus()) ? BigDecimal.ONE : BigDecimal.ZERO;
        BigDecimal differenceQuantity = actualQuantity.subtract(BigDecimal.ONE).setScale(2, RoundingMode.HALF_UP);
        BigDecimal differenceAmount = differenceQuantity.signum() == 0 ? BigDecimal.ZERO : money(item.bookAmount()).negate();
        return item.withActual(command.actualStatus(), blank(command.actualDepartmentCode()), blank(command.actualLocation()),
            blank(command.remark()), actualQuantity, differenceQuantity, differenceAmount, reason(command.actualStatus()));
    }

    private AssetInventoryItem createSurplusItem(AssetInventoryRecord inventory, AssetInventoryItemCommand command) {
        String name = blank(command.remark()).isBlank() ? "盘盈资产" : blank(command.remark());
        BigDecimal amount = money(command.surplusAmount());
        return new AssetInventoryItem(
            0, inventory.inventoryId(), inventory.tenantCode(), 0, null, name,
            "", "", blank(command.actualLocation()), "SURPLUS", blank(command.actualDepartmentCode()),
            blank(command.actualLocation()), blank(command.remark()), BigDecimal.ZERO, BigDecimal.ONE, BigDecimal.ONE,
            BigDecimal.ZERO, amount, "盘盈", 0, ""
        );
    }

    private List<VoucherEntryRequest> buildEntries(AssetBusinessScope scope, BusinessVoucherTemplate template,
        AssetInventoryItem item) {
        List<VoucherEntryRequest> entries = new ArrayList<>();
        if ("SURPLUS".equals(item.actualStatus())) {
            BigDecimal amount = money(item.differenceAmount());
            entries.add(entry(requiredSubject(template, ASSET_SUBJECT), summary(item), amount, BigDecimal.ZERO));
            entries.add(entry(requiredSubject(template, PRIOR_YEAR_SUBJECT), summary(item), BigDecimal.ZERO, amount));
            return entries;
        }
        FixedAsset asset = assetRepository.findById(scope, item.tenantCode(), item.assetId())
            .orElseThrow(() -> badRequest(4673, "盘亏资产卡片不存在"));
        BigDecimal originalValue = money(asset.capitalizationValue());
        BigDecimal accumulated = money(asset.accumulatedDepreciation());
        BigDecimal netValue = money(asset.netValue());
        entries.add(entry(requiredSubject(template, PENDING_SUBJECT), summary(item), netValue, BigDecimal.ZERO));
        entries.add(entry(requiredSubject(template, ACCUMULATED_SUBJECT), summary(item), accumulated, BigDecimal.ZERO));
        entries.add(entry(requiredSubject(template, ASSET_SUBJECT), summary(item), BigDecimal.ZERO, originalValue));
        return entries;
    }

    private VoucherEntryRequest entry(String subjectCode, String summary, BigDecimal debit, BigDecimal credit) {
        return new VoucherEntryRequest(subjectCode, summary, money(debit), money(credit), List.of(), null);
    }

    private AssetInventoryRecord requireInventory(AssetBusinessScope scope, String tenantCode, long inventoryId) {
        return inventoryRepository.findInventory(scope, tenantCode, inventoryId)
            .orElseThrow(() -> badRequest(4674, "未找到固定资产盘点单"));
    }

    private AssetInventoryResult toResult(AssetBusinessScope scope, AssetInventoryRecord inventory) {
        return new AssetInventoryResult(inventory.inventoryId(), inventory.inventoryNo(), inventory.inventoryName(),
            inventory.inventoryDate(), inventory.status(),
            inventoryRepository.findItems(scope, inventory.tenantCode(), inventory.inventoryId()));
    }

    private AssetInventoryResult requireInventoryReadback(AssetBusinessScope scope, AssetInventoryRecord expected,
            Map<Long, AssetInventoryItem> expectedItems) {
        var written = requireInventory(scope, expected.tenantCode(), expected.inventoryId());
        var result = toResult(scope, written);
        if (!expected.equals(written) || !expectedItems.equals(itemsById(result.items()))) {
            throw new TenantLifecycleFenceException("固定资产盘点单或明细读回不一致");
        }
        return result;
    }

    private static Map<Long, AssetInventoryItem> itemsById(List<AssetInventoryItem> items) {
        Map<Long, AssetInventoryItem> indexed = new LinkedHashMap<>();
        for (AssetInventoryItem item : items) {
            if (indexed.putIfAbsent(item.itemId(), item) != null) {
                throw new TenantLifecycleFenceException("资产盘点明细身份重复");
            }
        }
        return indexed;
    }

    private static boolean sameObservation(AssetInventoryItem before, AssetInventoryItem after) {
        return before != null && Objects.equals(before.actualStatus(), after.actualStatus())
            && Objects.equals(before.actualDepartmentCode(), after.actualDepartmentCode())
            && Objects.equals(before.actualLocation(), after.actualLocation()) && Objects.equals(before.remark(), after.remark())
            && sameAmount(before.actualQuantity(), after.actualQuantity())
            && sameAmount(before.differenceQuantity(), after.differenceQuantity())
            && sameAmount(before.differenceAmount(), after.differenceAmount())
            && Objects.equals(before.differenceReason(), after.differenceReason());
    }

    private static boolean sameAmount(BigDecimal before, BigDecimal after) {
        return before == null ? after == null : after != null && before.compareTo(after) == 0;
    }

    private static String inventoryAuditSnapshot(AssetInventoryResult result, Set<Long> affectedItemIds) {
        var snapshot = AUDIT_JSON.createObjectNode().put("inventoryId", Long.toString(result.inventoryId()))
            .put("status", result.status()).put("itemCount", result.items().size());
        if (!affectedItemIds.isEmpty()) {
            var affectedItems = snapshot.putArray("affectedItems");
            for (AssetInventoryItem item : result.items()) {
                if (affectedItemIds.contains(item.itemId())) {
                    affectedItems.addObject().put("itemId", Long.toString(item.itemId())).put("actualStatus", item.actualStatus());
                }
            }
        }
        return snapshot.toString();
    }

    private static String inventoryItemAuditSnapshot(AssetInventoryItem item) {
        var snapshot = AUDIT_JSON.createObjectNode().put("inventoryId", Long.toString(item.inventoryId()))
            .put("itemId", Long.toString(item.itemId())).put("actualStatus", item.actualStatus());
        if (item.voucherId() > 0) snapshot.put("voucherId", Long.toString(item.voucherId()));
        return snapshot.toString();
    }

    private String requiredSubject(BusinessVoucherTemplate template, String key) {
        String subjectCode = template.subjectMapping().get(key);
        if (subjectCode == null || subjectCode.isBlank()) {
            throw badRequest(4675, "固定资产盘点差异凭证模板缺少科目配置：" + key);
        }
        return subjectCode;
    }

    private String summary(AssetInventoryItem item) {
        return "固定资产盘点" + ("SURPLUS".equals(item.actualStatus()) ? "盘盈：" : "盘亏：") + item.assetName();
    }

    private String reason(String actualStatus) {
        return switch (actualStatus) {
            case "LOST" -> "盘亏";
            case "DAMAGED" -> "毁损";
            default -> "";
        };
    }

    private String blank(String value) {
        return value == null ? "" : value.trim();
    }

    private BigDecimal money(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value).setScale(2, RoundingMode.HALF_UP);
    }

    private BusinessException badRequest(int code, String message) {
        return new BusinessException(code, message, HttpStatus.BAD_REQUEST);
    }

    private void guardTenant(String tenantCode) {
        if (lifecycleWriteGuard != null) {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }

    private AssetBusinessScope inventoryScope(String tenantCode, AssetBusinessAction action) {
        if (routes == null) return null;
        if (action == AssetBusinessAction.INVENTORY_VIEW) return routes.currentAssetBusiness(tenantCode, action);
        if (action != AssetBusinessAction.INVENTORY_MANAGE && action != AssetBusinessAction.INVENTORY_VOUCHER) {
            throw new IllegalArgumentException("不支持的资产盘点路由动作");
        }
        var route = routes.currentExclusiveWrite();
        if (!tenantCode.equals(route.getTenantCode())) {
            throw new TenantLifecycleFenceException("盘点写入企业与当前身份不一致");
        }
        return routes.currentAssetBusiness(route, action);
    }

    private AssetBusinessScope inventoryWriteScope(String tenantCode, AssetBusinessAction action) {
        var scope = inventoryScope(tenantCode, action);
        try {
            guardTenant(tenantCode);
            return scope;
        } catch (RuntimeException | Error failure) {
            if (scope != null) scope.close();
            throw failure;
        }
    }

    private TenantBusinessAuditWriter.Context beginInventoryAudit(AssetBusinessScope scope, String action, long targetId) {
        if (scope == null) return null;
        if (moduleAudit == null) throw new IllegalStateException("资产企业审计写入器未装配");
        return moduleAudit.beginAsset(scope, action, "固定资产", Long.toString(targetId));
    }

    private void recordLegacyAudit(String action, String tenantCode, long targetId, String before, String after) {
        if (auditService != null) auditService.record(tenantCode, action, "固定资产", Long.toString(targetId), before, after);
    }

    private void ensurePeriodWritable(AssetBusinessScope scope, String tenantCode,
        LocalDate date, String actionName) {
        if (scope == null) {
            periodService.ensureAccountingMutationAllowed(tenantCode, date.getYear(), date.getMonthValue(), actionName);
        } else {
            periodService.ensureAccountingMutationAllowed(scope, date.getYear(), date.getMonthValue(), actionName);
        }
    }
}
