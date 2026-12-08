package com.fms.asset;

import com.fms.audit.AuditService;
import com.fms.audit.TenantAssetFundBusinessAudit;
import com.fms.auxiliary.AuxiliaryAssetReadMapper;
import com.fms.auxiliary.AuxiliaryGroupRecord;
import com.fms.auxiliary.AuxiliaryRepository;
import com.fms.businessvoucher.BusinessVoucherLinkService;
import com.fms.businessvoucher.BusinessVoucherTemplate;
import com.fms.businessvoucher.BusinessVoucherTemplateService;
import com.fms.common.exception.BusinessException;
import com.fms.period.AccountingPeriodService;
import com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AssetBusinessAction;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.ScheduledTaskScope;
import com.fms.voucher.VoucherCreateRequest;
import com.fms.voucher.VoucherEntryAuxiliaryRequest;
import com.fms.voucher.VoucherEntryRequest;
import com.fms.voucher.VoucherResponse;
import com.fms.voucher.VoucherService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.temporal.ChronoUnit;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AssetDepreciationPostingService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String BUSINESS_MODULE = "\u56fa\u5b9a\u8d44\u4ea7";
    private static final String TEMPLATE_BUSINESS_TYPE = "\u6298\u65e7\u8ba1\u63d0";
    private static final String LINK_BUSINESS_TYPE = "\u56fa\u5b9a\u8d44\u4ea7-\u6298\u65e7\u8ba1\u63d0";
    private static final String ACTION = "ASSET_DEPRECIATION";
    private static final String EXPENSE_KEY = "\u6298\u65e7\u8d39\u7528";
    private static final String ACCUMULATED_KEY = "\u7d2f\u8ba1\u6298\u65e7";
    private static final String DEPARTMENT_DIMENSION = "DEPARTMENT";

    private final AssetDepreciationPreviewService previewService;
    private final FixedAssetRepository assetRepository;
    private final AssetDepreciationBatchRepository batchRepository;
    private final BusinessVoucherTemplateService templateService;
    private final VoucherService voucherService;
    private final BusinessVoucherLinkService linkService;
    private final AuditService auditService;
    private final AuxiliaryRepository auxiliaryRepository;
    private final AccountingPeriodService periodService;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final TenantTableRouteService tableRouteService;
    private final AssetDepreciationBatchMapper batchMapper;
    private final AuxiliaryAssetReadMapper fixedAuxiliaryReadMapper;
    private TenantAssetFundBusinessAudit moduleAudit;

    public AssetDepreciationPostingService(
        AssetDepreciationPreviewService previewService,
        FixedAssetRepository assetRepository,
        AssetDepreciationBatchRepository batchRepository,
        BusinessVoucherTemplateService templateService,
        VoucherService voucherService,
        BusinessVoucherLinkService linkService,
        AuditService auditService,
        AuxiliaryRepository auxiliaryRepository,
        AccountingPeriodService periodService
    ) {
        this(previewService, assetRepository, batchRepository, templateService, voucherService, linkService,
            auditService, auxiliaryRepository, periodService, null, null, null);
    }

    public AssetDepreciationPostingService(
        AssetDepreciationPreviewService previewService,
        FixedAssetRepository assetRepository,
        AssetDepreciationBatchRepository batchRepository,
        BusinessVoucherTemplateService templateService,
        VoucherService voucherService,
        BusinessVoucherLinkService linkService,
        AuditService auditService,
        AuxiliaryRepository auxiliaryRepository,
        AccountingPeriodService periodService,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this(previewService, assetRepository, batchRepository, templateService, voucherService, linkService,
            auditService, auxiliaryRepository, periodService, lifecycleWriteGuard, null, null);
    }

    public AssetDepreciationPostingService(
        AssetDepreciationPreviewService previewService,
        FixedAssetRepository assetRepository,
        AssetDepreciationBatchRepository batchRepository,
        BusinessVoucherTemplateService templateService,
        VoucherService voucherService,
        BusinessVoucherLinkService linkService,
        AuditService auditService,
        AuxiliaryRepository auxiliaryRepository,
        AccountingPeriodService periodService,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService tableRouteService,
        AssetDepreciationBatchMapper batchMapper
    ) {
        this(previewService, assetRepository, batchRepository, templateService, voucherService, linkService,
            auditService, auxiliaryRepository, periodService, lifecycleWriteGuard, tableRouteService, batchMapper, null);
    }

    @Autowired
    public AssetDepreciationPostingService(
        AssetDepreciationPreviewService previewService,
        FixedAssetRepository assetRepository,
        AssetDepreciationBatchRepository batchRepository,
        BusinessVoucherTemplateService templateService,
        VoucherService voucherService,
        BusinessVoucherLinkService linkService,
        AuditService auditService,
        AuxiliaryRepository auxiliaryRepository,
        AccountingPeriodService periodService,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService tableRouteService,
        AssetDepreciationBatchMapper batchMapper,
        AuxiliaryAssetReadMapper fixedAuxiliaryReadMapper
    ) {
        this.previewService = previewService;
        this.assetRepository = assetRepository;
        this.batchRepository = batchRepository;
        this.templateService = templateService;
        this.voucherService = voucherService;
        this.linkService = linkService;
        this.auditService = auditService;
        this.auxiliaryRepository = auxiliaryRepository;
        this.periodService = periodService;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.tableRouteService = tableRouteService;
        this.batchMapper = batchMapper;
        this.fixedAuxiliaryReadMapper = fixedAuxiliaryReadMapper;
    }

    @Autowired
    public void setModuleAudit(TenantAssetFundBusinessAudit moduleAudit) {
        this.moduleAudit = moduleAudit;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public AssetDepreciationPostingResult post(AssetDepreciationPostingRequest request) {
        if (tableRouteService != null) {
            return postManualRouted(request).result();
        }
        guardTenant(request.tenantCode());
        ensurePeriodWritable(null, request.tenantCode(), request.year(), request.month(), "计提折旧");
        batchRepository.findByPeriod(request.tenantCode(), request.year(), request.month())
            .ifPresent(batch -> {
                throw badRequest(4630, "本期折旧已计提，请勿重复操作");
            });
        AssetDepreciationPreview preview = previewService.preview(request.tenantCode(), request.year(), request.month());
        if (!preview.canProceed()) {
            throw badRequest(4631, "\u6298\u65e7\u8ba1\u63d0\u524d\u4ecd\u6709\u672a\u5904\u7406\u4e8b\u9879\uff1a" + String.join("\uff1b", preview.blockers()));
        }
        if (preview.items().isEmpty()) {
            throw badRequest(4632, "\u672c\u671f\u6ca1\u6709\u53ef\u8ba1\u63d0\u6298\u65e7\u7684\u56fa\u5b9a\u8d44\u4ea7");
        }
        BusinessVoucherTemplate template = templateService.match(request.tenantCode(), BUSINESS_MODULE,
                TEMPLATE_BUSINESS_TYPE, Map.of("period", periodCode(request.year(), request.month())))
            .orElseThrow(() -> badRequest(4633, "\u8bf7\u5148\u914d\u7f6e\u56fa\u5b9a\u8d44\u4ea7\u6298\u65e7\u8ba1\u63d0\u51ed\u8bc1\u6a21\u677f"));
        String accumulatedSubjectCode = requiredSubject(template, ACCUMULATED_KEY);
        String batchNo = "DEP-" + request.year() + String.format("%02d", request.month()) + "-"
            + String.format("%04d", batchRepository.nextId());

        List<AssetDepreciationBatchDetail> details = new ArrayList<>();
        Map<String, VoucherEntryRequest> debitEntries = new LinkedHashMap<>();
        BigDecimal total = BigDecimal.ZERO;
        for (AssetDepreciationPreviewItem item : preview.items()) {
            FixedAsset asset = assetRepository.findById(item.assetId())
                .filter(found -> found.tenantCode().equals(request.tenantCode()))
                .orElseThrow(() -> badRequest(4634, "\u6298\u65e7\u8d44\u4ea7\u4e0d\u5b58\u5728\uff1a" + item.assetCode()));
            String departmentCode = asset.dimensionsOrEmpty().get(DEPARTMENT_DIMENSION);
            if (departmentCode == null || departmentCode.isBlank()) {
                throw badRequest(4635, "\u56fa\u5b9a\u8d44\u4ea7\u672a\u8bbe\u7f6e\u90e8\u95e8\u7ef4\u5ea6\uff1a" + asset.assetCode());
            }
            String expenseSubjectCode = expenseSubject(request.tenantCode(), template, departmentCode);
            BigDecimal amount = item.currentDepreciation().setScale(2, RoundingMode.HALF_UP);
            total = total.add(amount);
            details.add(new AssetDepreciationBatchDetail(asset.assetId(), asset.assetCode(), asset.assetName(),
                departmentCode, expenseSubjectCode, amount, item.accumulatedBefore(), asset.netValue(),
                item.accumulatedAfter(), item.netValueAfter(), asset.depreciationMethod(), asset.defaultUsefulYears(),
                asset.residualRate(), calculationFormula(asset.depreciationMethod())));
            addDebitEntry(debitEntries, expenseSubjectCode, departmentCode, amount, summary(request));
        }
        total = total.setScale(2, RoundingMode.HALF_UP);
        List<VoucherEntryRequest> entries = new ArrayList<>(debitEntries.values());
        entries.add(new VoucherEntryRequest(accumulatedSubjectCode, summary(request), BigDecimal.ZERO, total, List.of(), null));
        VoucherResponse voucher = voucherService.create(new VoucherCreateRequest(
            request.tenantCode(),
            request.year(),
            request.month(),
            null,
            "\u8bb0",
            YearMonth.of(request.year(), request.month()).atEndOfMonth(),
            summary(request),
            BUSINESS_MODULE,
            batchNo,
            entries
        ));
        AssetDepreciationBatch batch = batchRepository.save(new AssetDepreciationBatch(
            Long.parseLong(batchNo.substring(batchNo.lastIndexOf('-') + 1)),
            request.tenantCode(),
            request.year(),
            request.month(),
            batchNo,
            total,
            voucher.voucherId(),
            voucher.internalNo(),
            "POSTED",
            details,
            LocalDateTime.now()
        ));
        for (AssetDepreciationBatchDetail detail : details) {
            assetRepository.findById(detail.assetId()).ifPresent(asset -> {
                assetRepository.save(asset.withAccumulatedDepreciation(detail.accumulatedAfter(),
                    detail.netValueAfter().compareTo(BigDecimal.ZERO) <= 0));
            });
        }
        templateService.createSnapshot(request.tenantCode(), template.templateId(), voucher.voucherId(),
            LINK_BUSINESS_TYPE, batch.batchId(), Map.of("\u671f\u95f4", periodCode(request.year(), request.month())));
        linkService.create(request.tenantCode(), LINK_BUSINESS_TYPE, batch.batchId(), ACTION, voucher.voucherId());
        auditService.record(request.tenantCode(), "\u56fa\u5b9a\u8d44\u4ea7\u6298\u65e7\u8ba1\u63d0", "\u56fa\u5b9a\u8d44\u4ea7\u6298\u65e7",
            String.valueOf(batch.batchId()), "\u8349\u7a3f\u51ed\u8bc1", voucher.internalNo());
        return toResult(batch);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PostedBatch postForManualTask(AssetDepreciationPostingRequest request) {
        return postManualRouted(request);
    }

    private PostedBatch postManualRouted(AssetDepreciationPostingRequest request) {
        if (tableRouteService == null || batchMapper == null) throw new IllegalStateException("折旧批次固定表映射器未配置");
        try (AssetBusinessScope scope = batchWriteScope(request.tenantCode())) {
            guardTenant(request.tenantCode());
            return postRouted(scope, null, request);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public PostedBatch postForScheduled(ScheduledTaskScope scheduled, AssetBusinessScope scope,
        AssetDepreciationPostingRequest request) {
        if (scheduled == null || scope == null || request == null || batchMapper == null
            || scheduled.getTaskKind() != TenantTableRouteService.ScheduledTaskKind.ASSET_DEPRECIATION
            || !scheduled.getTenantCode().equals(request.tenantCode())
            || !scope.getTenantCode().equals(request.tenantCode())
            || scheduled.getPeriod().getYear() != request.year()
            || scheduled.getPeriod().getMonthValue() != request.month()) {
            throw new TenantLifecycleFenceException("定时折旧企业、期间或固定表作用域不匹配");
        }
        scheduled.checkCurrentAction();
        return postRouted(scope, scheduled, request);
    }

    private PostedBatch postRouted(AssetBusinessScope scope, ScheduledTaskScope scheduled,
        AssetDepreciationPostingRequest request) {
        if (scope == null || !scope.getTenantCode().equals(request.tenantCode()) || batchMapper == null
            || fixedAuxiliaryReadMapper == null) {
            throw new TenantLifecycleFenceException("固定表折旧依赖或企业作用域无效");
        }
        ensurePeriodWritable(scope, request.tenantCode(), request.year(), request.month(), "计提折旧");
        if (batchMapper.existsActivePeriod(scope, request.year(), request.month())) {
            throw badRequest(4630, "本期折旧已计提，请勿重复操作");
        }
        AssetDepreciationPreview preview = previewService.previewAfterPeriodCheck(scope, request.tenantCode(),
            request.year(), request.month());
        if (!preview.canProceed()) {
            throw badRequest(4631, "折旧计提前仍有未处理事项：" + String.join("；", preview.blockers()));
        }
        if (preview.items().isEmpty()) throw badRequest(4632, "本期没有可计提折旧的固定资产");
        BusinessVoucherTemplate template = templateService.match(scope, BUSINESS_MODULE, TEMPLATE_BUSINESS_TYPE,
                Map.of("period", periodCode(request.year(), request.month())))
            .orElseThrow(() -> badRequest(4633, "请先配置固定资产折旧计提凭证模板"));
        String accumulatedSubjectCode = requiredSubject(template, ACCUMULATED_KEY);
        long batchId = batchMapper.nextBatchId(scope);
        String batchNo = "DEP-" + request.year() + String.format("%02d", request.month()) + "-"
            + String.format("%04d", batchId);
        List<AssetDepreciationBatchDetail> details = new ArrayList<>();
        List<String> calculationSnapshots = new ArrayList<>();
        Map<String, VoucherEntryRequest> debitEntries = new LinkedHashMap<>();
        BigDecimal total = BigDecimal.ZERO;
        for (AssetDepreciationPreviewItem item : preview.items()) {
            FixedAsset asset = assetRepository.findById(scope, request.tenantCode(), item.assetId())
                .orElseThrow(() -> badRequest(4634, "折旧资产不存在：" + item.assetCode()));
            String departmentCode = asset.dimensionsOrEmpty().get(DEPARTMENT_DIMENSION);
            if (departmentCode == null || departmentCode.isBlank()) {
                throw badRequest(4635, "固定资产未设置部门维度：" + asset.assetCode());
            }
            String expenseSubjectCode = expenseSubject(scope, template, departmentCode);
            BigDecimal amount = item.currentDepreciation().setScale(2, RoundingMode.HALF_UP);
            total = total.add(amount);
            details.add(new AssetDepreciationBatchDetail(asset.assetId(), asset.assetCode(), asset.assetName(),
                departmentCode, expenseSubjectCode, amount, item.accumulatedBefore(), asset.netValue(),
                item.accumulatedAfter(), item.netValueAfter(), asset.depreciationMethod(), asset.defaultUsefulYears(),
                asset.residualRate(), calculationFormula(asset.depreciationMethod())));
            calculationSnapshots.add(calculationSnapshot(request, asset, item));
            addDebitEntry(debitEntries, expenseSubjectCode, departmentCode, amount, summary(request));
        }
        total = total.setScale(2, RoundingMode.HALF_UP);
        List<VoucherEntryRequest> entries = new ArrayList<>(debitEntries.values());
        entries.add(new VoucherEntryRequest(accumulatedSubjectCode, summary(request), BigDecimal.ZERO, total,
            List.of(), null));
        VoucherCreateRequest voucherRequest = new VoucherCreateRequest(request.tenantCode(), request.year(),
            request.month(), null, "记", YearMonth.of(request.year(), request.month()).atEndOfMonth(),
            summary(request), BUSINESS_MODULE, batchNo, entries);
        if (scheduled == null && moduleAudit == null) throw new IllegalStateException("资产企业审计写入器未装配");
        var audit = scheduled == null ? moduleAudit.beginAsset(scope, "固定资产折旧计提", "固定资产折旧", Long.toString(batchId)) : null;
        VoucherResponse voucher = scheduled == null
            ? voucherService.create(voucherRequest) : voucherService.createForScheduled(scheduled, voucherRequest);
        ZonedDateTime createdAt = ZonedDateTime.now();
        AssetDepreciationBatch batch = new AssetDepreciationBatch(batchId, request.tenantCode(), request.year(),
            request.month(), batchNo, total, voucher.voucherId(), voucher.internalNo(), "POSTED", details,
            createdAt.toLocalDateTime());
        batchMapper.insertBatch(scope, batch, calculationSnapshots);
        for (AssetDepreciationBatchDetail detail : details) {
            batchMapper.updateAccumulatedDepreciation(scope, detail.assetId(), detail.accumulatedBefore(),
                detail.accumulatedAfter(), detail.netValueAfter().compareTo(BigDecimal.ZERO) <= 0,
                LocalDateTime.now());
        }
        templateService.createSnapshot(scope, template.templateId(), voucher.voucherId(), LINK_BUSINESS_TYPE,
            batch.batchId(), Map.of("期间", periodCode(request.year(), request.month())));
        linkService.create(scope, LINK_BUSINESS_TYPE, batch.batchId(), ACTION, voucher.voucherId());
        AssetDepreciationBatch written = requireBatchReadback(scope, batch, "POSTED");
        var link = linkService.find(scope, LINK_BUSINESS_TYPE, written.batchId(), ACTION).orElse(null);
        if (link == null || link.voucherId() != written.voucherId()) {
            throw new TenantLifecycleFenceException("折旧计提凭证关联读回不一致");
        }
        if (audit != null) {
            var proof = new DepreciationAuditProof(scope, written, voucher, false, createdAt.toInstant());
            moduleAudit.appendDepreciationSuccess(audit, proof, TenantAssetFundBusinessAudit.Snapshot.empty(),
                new TenantAssetFundBusinessAudit.Snapshot(written.status(), null, written.voucherId()));
        }
        return new PostedBatch(toResult(written), written.tenantCode(), scheduled, voucher.businessNo());
    }

    /** 折旧批次和凭证关联均已读回；只允许同一次真实调度确认任务完成。 */
    public static final class PostedBatch {
        private final AssetDepreciationPostingResult result;
        private final String tenantCode;
        private final ScheduledTaskScope scheduled;
        private final String voucherBusinessNo;
        private final Thread owner = Thread.currentThread();
        private boolean claimed;

        private PostedBatch(AssetDepreciationPostingResult result, String tenantCode, ScheduledTaskScope scheduled,
            String voucherBusinessNo) {
            this.result = result;
            this.tenantCode = tenantCode;
            this.scheduled = scheduled;
            this.voucherBusinessNo = voucherBusinessNo;
        }

        public AssetDepreciationPostingResult result() { return result; }

        public com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity claimTaskResult(ScheduledTaskScope scope,
            AssetDepreciationTask task) {
            if (scope == null || scope != scheduled) {
                throw new TenantLifecycleFenceException("自动折旧任务与本次实际制证结果不一致");
            }
            scope.checkCurrentAction();
            claimTaskAssociation(task);
            return new com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity("asset.depreciation.task-completed.v1",
                voucherBusinessNo, null);
        }

        com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity manualCompletionIdentity(AssetBusinessScope scope) {
            if (Thread.currentThread() != owner || scheduled != null || !tenantCode.equals(scope.getTenantCode())
                || voucherBusinessNo == null || voucherBusinessNo.isBlank() || voucherBusinessNo.length() > 64
                || !java.nio.charset.StandardCharsets.US_ASCII.newEncoder().canEncode(voucherBusinessNo)) {
                throw new TenantLifecycleFenceException("手工折旧任务与原制证来源不一致");
            }
            scope.checkCurrentAction();
            return new com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity(
                "asset.depreciation.manual-task-completed.v1", voucherBusinessNo, null);
        }

        DepreciationAuditProof prepareManualCompletion(AssetBusinessScope scope, AssetDepreciationTask task, Instant completedAt) {
            var identity = manualCompletionIdentity(scope);
            claimTaskAssociation(task);
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override public void afterCompletion(int status) {
                        if (status == STATUS_ROLLED_BACK) claimed = false;
                    }
                });
            return new DepreciationAuditProof(scope, task.taskId(), "执行折旧任务", "折旧任务",
                identity.sourceNamespace(), identity.eventKey(), completedAt, false);
        }

        private void claimTaskAssociation(AssetDepreciationTask task) {
            if (claimed || task == null || task.taskId() <= 0 || !"草稿已生成".equals(task.status())
                || !tenantCode.equals(task.tenantCode()) || result.year() != task.year() || result.month() != task.month()
                || !Long.valueOf(result.batchId()).equals(task.batchId()) || !Long.valueOf(result.voucherId()).equals(task.voucherId())
                || !java.util.Objects.equals(result.voucherInternalNo(), task.voucherInternalNo())
                || voucherBusinessNo == null || voucherBusinessNo.isBlank() || voucherBusinessNo.length() > 64
                || !java.nio.charset.StandardCharsets.US_ASCII.newEncoder().canEncode(voucherBusinessNo)) {
                throw new TenantLifecycleFenceException("折旧任务与本次实际制证结果不一致");
            }
            claimed = true;
        }
    }

    private String calculationSnapshot(AssetDepreciationPostingRequest request, FixedAsset asset,
        AssetDepreciationPreviewItem item) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("期间", periodCode(request.year(), request.month()));
        snapshot.put("折旧方法", item.depreciationMethod());
        snapshot.put("原值", asset.capitalizationValue());
        snapshot.put("净残值", asset.residualValue());
        snapshot.put("期初累计折旧", item.accumulatedBefore());
        snapshot.put("预计使用年限", asset.defaultUsefulYears());
        snapshot.put("已使用月数", Math.toIntExact(ChronoUnit.MONTHS.between(
            YearMonth.from(asset.capitalizationDate()).plusMonths(1), YearMonth.of(request.year(), request.month()))));
        snapshot.put("预计总工作量", item.totalWorkload());
        snapshot.put("本期工作量", item.currentWorkload());
        snapshot.put("本期折旧", item.currentDepreciation());
        snapshot.put("期末累计折旧", item.accumulatedAfter());
        snapshot.put("期末净值", item.netValueAfter());
        try {
            return JSON.writeValueAsString(snapshot);
        } catch (JsonProcessingException invalid) {
            throw new TenantLifecycleFenceException("折旧计算快照无法编码");
        }
    }

    private String calculationFormula(String method) {
        return switch (method) {
            case "平均年限法" -> "（原值－预计净残值）÷预计使用月数";
            case "工作量法" -> "（原值－预计净残值）×本期工作量÷预计总工作量";
            case "双倍余额递减法" -> "期初账面净值×2÷预计使用年限÷12；最后两年改按剩余可折旧额平均摊销";
            case "年数总和法" -> "（原值－预计净残值）×尚可使用年数÷年数总和÷12";
            default -> "按资产卡片折旧参数计算";
        };
    }

    /**
     * 只读校验自动折旧所需的凭证模板、累计折旧科目、费用科目和部门维度。
     * 不创建批次或凭证，供启用自动折旧前展示阻断项。
     */
    public List<String> validateConfiguration(String tenantCode, int year, int month) {
        AssetDepreciationPreview preview = previewService.preview(tenantCode, year, month);
        BusinessVoucherTemplate template = templateService.match(tenantCode, BUSINESS_MODULE,
                TEMPLATE_BUSINESS_TYPE, Map.of("period", periodCode(year, month)))
            .orElse(null);
        if (template == null) {
            return List.of("请先配置固定资产折旧计提凭证模板");
        }
        List<String> blockers = new ArrayList<>();
        if (template.subjectMapping().getOrDefault(ACCUMULATED_KEY, "").isBlank()) {
            blockers.add("折旧凭证模板缺少累计折旧科目");
        }
        Set<String> checkedDepartments = new HashSet<>();
        for (AssetDepreciationPreviewItem item : preview.items()) {
            FixedAsset asset = assetRepository.findById(item.assetId()).orElse(null);
            if (asset == null || !tenantCode.equals(asset.tenantCode())) {
                blockers.add("折旧资产不存在：" + item.assetCode());
                continue;
            }
            String departmentCode = asset.dimensionsOrEmpty().get(DEPARTMENT_DIMENSION);
            if (departmentCode == null || departmentCode.isBlank()) {
                blockers.add("固定资产未设置部门维度：" + asset.assetCode());
                continue;
            }
            if (!checkedDepartments.add(departmentCode)) continue;
            try {
                expenseSubject(tenantCode, template, departmentCode);
            } catch (BusinessException exception) {
                blockers.add("部门 " + departmentCode + " 未配置折旧费用科目");
            }
        }
        return blockers.stream().distinct().toList();
    }

    List<String> validateConfiguration(AssetBusinessScope scope, String tenantCode, int year, int month) {
        if (scope == null || !scope.getTenantCode().equals(tenantCode)) {
            throw new TenantLifecycleFenceException("折旧配置校验缺少匹配的企业业务作用域");
        }
        AssetDepreciationPreview preview = previewService.preview(scope, tenantCode, year, month);
        BusinessVoucherTemplate template = templateService.match(scope, BUSINESS_MODULE, TEMPLATE_BUSINESS_TYPE,
                Map.of("period", periodCode(year, month)))
            .orElse(null);
        if (template == null) return List.of("请先配置固定资产折旧计提凭证模板");
        List<String> blockers = new ArrayList<>();
        if (template.subjectMapping().getOrDefault(ACCUMULATED_KEY, "").isBlank()) {
            blockers.add("折旧凭证模板缺少累计折旧科目");
        }
        boolean hasDepartmentGroupMapping = template.subjectMapping().keySet().stream()
            .anyMatch(key -> key.startsWith(EXPENSE_KEY + ":组织层级:"));
        Set<String> checkedDepartments = new HashSet<>();
        for (AssetDepreciationPreviewItem item : preview.items()) {
            FixedAsset asset = assetRepository.findById(scope, tenantCode, item.assetId()).orElse(null);
            if (asset == null) {
                blockers.add("折旧资产不存在：" + item.assetCode());
                continue;
            }
            String departmentCode = asset.dimensionsOrEmpty().get(DEPARTMENT_DIMENSION);
            if (departmentCode == null || departmentCode.isBlank()) {
                blockers.add("固定资产未设置部门维度：" + asset.assetCode());
                continue;
            }
            if (!checkedDepartments.add(departmentCode)) continue;
            try {
                if (template.subjectMapping().getOrDefault(EXPENSE_KEY + ":部门:" + departmentCode, "").isBlank()
                    && !hasDepartmentGroupMapping) {
                    requiredSubject(template, EXPENSE_KEY);
                } else {
                    expenseSubject(scope, template, departmentCode);
                }
            } catch (BusinessException exception) {
                blockers.add("部门 " + departmentCode + " 未配置折旧费用科目");
            }
        }
        return blockers.stream().distinct().toList();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AssetDepreciationPostingResult> listBatches(String tenantCode, Integer year, Integer month) {
        if (tableRouteService != null) {
            if (batchMapper == null) throw new IllegalStateException("折旧批次固定表映射器未配置");
            try (AssetBusinessScope scope = tableRouteService.currentAssetBusiness(tenantCode,
                AssetBusinessAction.DEPRECIATION_VIEW)) {
                return batchMapper.findBatches(scope, year, month).stream().map(this::toResult).toList();
            }
        }
        return batchRepository.findByTenant(tenantCode).stream()
            .filter(batch -> year == null || batch.year() == year)
            .filter(batch -> month == null || batch.month() == month)
            .sorted(Comparator.comparing(AssetDepreciationBatch::createdAt).reversed())
            .map(this::toResult)
            .toList();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssetDepreciationPostingResult batchDetail(String tenantCode, long batchId) {
        if (tableRouteService != null) {
            if (batchMapper == null) throw new IllegalStateException("折旧批次固定表映射器未配置");
            try (AssetBusinessScope scope = tableRouteService.currentAssetBusiness(tenantCode,
                AssetBusinessAction.DEPRECIATION_VIEW)) {
                AssetDepreciationBatch batch = batchMapper.findBatch(scope, batchId);
                if (batch == null) throw badRequest(4637, "折旧批次不存在");
                return toResult(batch);
            }
        }
        return batchRepository.findById(tenantCode, batchId)
            .map(this::toResult)
            .orElseThrow(() -> badRequest(4637, "\u6298\u65e7\u6279\u6b21\u4e0d\u5b58\u5728"));
    }

    AssetDepreciationBatchRow activeBatchForRecovery(AssetBusinessScope scope, int year, int month) {
        if (batchMapper == null) throw new IllegalStateException("折旧批次固定表映射器未配置");
        return batchMapper.findActiveBatchRow(scope, year, month);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssetDepreciationPostingResult cancel(String tenantCode, long batchId) {
        guardTenant(tenantCode);
        if (tableRouteService != null) {
            throw new TenantLifecycleFenceException("企业折旧撤销须由任务服务同步批次、资产与原任务关联");
        }
        AssetDepreciationBatch batch = batchRepository.findById(tenantCode, batchId)
            .orElseThrow(() -> badRequest(4637, "\u6298\u65e7\u6279\u6b21\u4e0d\u5b58\u5728"));
        ensurePeriodWritable(null, batch.tenantCode(), batch.year(), batch.month(), "撤销折旧");
        if (!"POSTED".equals(batch.status())) {
            throw badRequest(4638, "\u53ea\u6709\u5df2\u8ba1\u63d0\u7684\u6298\u65e7\u6279\u6b21\u5141\u8bb8\u64a4\u9500");
        }
        voucherService.cancelForDepreciation(batch.voucherId());
        for (AssetDepreciationBatchDetail detail : batch.details()) {
            assetRepository.findById(detail.assetId()).ifPresent(asset -> {
                assetRepository.save(asset.withAccumulatedDepreciation(detail.accumulatedBefore(),
                    detail.netValueBefore().compareTo(BigDecimal.ZERO) <= 0));
            });
        }
        AssetDepreciationBatch cancelled = batchRepository.save(new AssetDepreciationBatch(
            batch.batchId(),
            batch.tenantCode(),
            batch.year(),
            batch.month(),
            batch.batchNo(),
            batch.totalAmount(),
            batch.voucherId(),
            batch.voucherInternalNo(),
            "CANCELLED",
            batch.details(),
            batch.createdAt()
        ));
        auditService.record(tenantCode, "\u56fa\u5b9a\u8d44\u4ea7\u6298\u65e7\u64a4\u9500", "\u56fa\u5b9a\u8d44\u4ea7\u6298\u65e7",
            String.valueOf(batch.batchId()), "\u5df2\u8ba1\u63d0", "\u5df2\u64a4\u9500");
        return toResult(cancelled);
    }

    static final String BATCH_CANCELLATION_SOURCE = "asset.depreciation.batch-cancelled.v1";
    static final String TASK_CANCELLATION_SOURCE = "asset.depreciation.task-cancelled.v1";

    String cancellationVoidBusinessNo(AssetBusinessScope scope, AssetDepreciationBatchRow batch) {
        ensurePeriodWritable(scope, scope.getTenantCode(), batch.accountingYear(), batch.accountingMonth(), "撤销折旧");
        if (!"POSTED".equals(batch.status()) || batch.detailsIsNull() != 0) {
            throw badRequest(4638, "只有具有完整明细的已计提折旧批次允许撤销");
        }
        return voucherService.depreciationVoidBusinessNo(scope, batch.voucherId());
    }

    Cancellation cancelInScope(AssetBusinessScope scope, long batchId) {
        return cancelInScope(scope, batchId, null);
    }

    Cancellation cancelInScope(AssetBusinessScope scope, long batchId, TenantBusinessArchive archive) {
        if (scope == null) {
            throw new TenantLifecycleFenceException("折旧撤销缺少调整作用域");
        }
        if (batchMapper == null) throw new IllegalStateException("折旧批次固定表映射器未配置");
        AssetDepreciationBatch batch = batchMapper.findBatch(scope, batchId);
        if (batch == null) throw badRequest(4637, "折旧批次不存在");
        ensurePeriodWritable(scope, batch.tenantCode(), batch.year(), batch.month(), "撤销折旧");
        if (!"POSTED".equals(batch.status()) || batch.details() == null || batch.details().isEmpty()) {
            throw badRequest(4638, "只有具有完整明细的已计提折旧批次允许撤销");
        }
        for (AssetDepreciationBatchDetail detail : batch.details()) {
            if (detail.accumulatedBefore() == null || detail.accumulatedAfter() == null
                || detail.netValueBefore() == null) {
                throw new TenantLifecycleFenceException("折旧批次缺少精确资产恢复值，已停止撤销");
            }
        }

        if (moduleAudit == null) throw new IllegalStateException("资产企业审计写入器未装配");
        var pendingAudit = moduleAudit.beginDepreciationBatchCancellation(scope, batch.batchId());
        var voucher = voucherService.cancelForDepreciation(batch.voucherId());
        if (!batch.tenantCode().equals(voucher.written().tenantCode())) {
            throw new TenantLifecycleFenceException("折旧撤销凭证写后企业不一致");
        }
        String taskStatus = switch (voucher.operation()) {
            case VOID -> "已撤销";
            case RED_REVERSAL -> "已冲销";
        };
        for (AssetDepreciationBatchDetail detail : batch.details()) {
            batchMapper.updateAccumulatedDepreciation(scope, detail.assetId(), detail.accumulatedAfter(),
                detail.accumulatedBefore(), detail.netValueBefore().compareTo(BigDecimal.ZERO) <= 0,
                LocalDateTime.now());
        }
        Instant cancelledAt = Instant.now();
        batchMapper.updateBatchStatus(scope, batch, "POSTED", "CANCELLED");
        AssetDepreciationBatch cancelled = requireBatchReadback(scope, batch, "CANCELLED");
        var proof = new DepreciationAuditProof(scope, cancelled, voucher.written(), true, cancelledAt);
        var preparedAudit = pendingAudit.prepare(
            new TenantAssetFundBusinessAudit.Snapshot(batch.status(), null, batch.voucherId()),
            new TenantAssetFundBusinessAudit.Snapshot(cancelled.status(), null, voucher.written().voucherId()), proof, archive);
        return new Cancellation(toResult(cancelled), taskStatus, preparedAudit, proof);
    }

    AssetDepreciationBatchRow batchRowForAdjustment(AssetBusinessScope scope, long batchId) {
        if (batchMapper == null) throw new IllegalStateException("折旧批次固定表映射器未配置");
        return batchMapper.findBatchRow(scope, batchId);
    }

    record Cancellation(AssetDepreciationPostingResult result, String taskStatus,
        TenantAssetFundBusinessAudit.PreparedAssetCancellation audit, DepreciationAuditProof batchProof) {

        String existingVoucherBusinessNo() {
            return batchProof.requireNewSource ? null : batchProof.businessNo;
        }

        DepreciationAuditProof prepareTaskAudit(AssetBusinessScope scope, AssetDepreciationTask task, ZonedDateTime finished) {
            if (scope != batchProof.sourceScope || task == null || task.taskId() <= 0 || !taskStatus.equals(task.status())
                || !scope.getTenantCode().equals(task.tenantCode()) || result.year() != task.year() || result.month() != task.month()
                || !Long.valueOf(result.batchId()).equals(task.batchId()) || !Long.valueOf(result.voucherId()).equals(task.voucherId())
                || !java.util.Objects.equals(result.voucherInternalNo(), task.voucherInternalNo())
                || finished == null || !finished.toLocalDateTime().equals(task.finishedAt())) {
                throw new TenantLifecycleFenceException("折旧撤销任务与实际批次及凭证读回不一致");
            }
            return new DepreciationAuditProof(scope, task.taskId(), "撤销折旧任务", "折旧任务",
                TASK_CANCELLATION_SOURCE, batchProof.businessNo, finished.toInstant(), batchProof.requireNewSource);
        }
    }

    /** 使用真实折旧制证结果签发批次和任务的成功审计来源。 */
    public static final class DepreciationAuditProof {
        private final AssetBusinessScope sourceScope;
        private final Thread owner = Thread.currentThread();
        private final long targetId;
        private final String action;
        private final String targetType;
        private final String namespace;
        private final String businessNo;
        private final String occurredAtIso;
        private final boolean requireNewSource;
        private boolean claimed;

        private DepreciationAuditProof(AssetBusinessScope sourceScope, AssetDepreciationBatch batch,
            VoucherResponse voucher, boolean cancellation, Instant occurredAt) {
            this(sourceScope, batch.batchId(), cancellation ? "固定资产折旧撤销" : "固定资产折旧计提", "固定资产折旧",
                cancellation ? BATCH_CANCELLATION_SOURCE : "asset.depreciation.batch-posted.v1",
                voucher.businessNo(), occurredAt, !cancellation || batch.voucherId() != voucher.voucherId());
            if (batch.batchId() <= 0 || !sourceScope.getTenantCode().equals(batch.tenantCode())
                || !batch.tenantCode().equals(voucher.tenantCode()) || voucher.voucherId() <= 0
                || !(cancellation ? "CANCELLED" : "POSTED").equals(batch.status())
                || !cancellation && batch.voucherId() != voucher.voucherId()) {
                throw new TenantLifecycleFenceException("折旧批次审计与真实凭证结果不一致");
            }
        }

        private DepreciationAuditProof(AssetBusinessScope sourceScope, long targetId, String action,
            String targetType, String namespace, String businessNo, Instant occurredAt, boolean requireNewSource) {
            if (requireNewSource && businessNo == null) {
                throw new TenantLifecycleFenceException("本次折旧新凭证缺少已签发的永久业务编号");
            }
            if (businessNo != null && (businessNo.isBlank() || businessNo.length() > 64
                || !java.nio.charset.StandardCharsets.US_ASCII.newEncoder().canEncode(businessNo))) {
                throw new TenantLifecycleFenceException("折旧审计的永久凭证编号不可核");
            }
            sourceScope.checkCurrentAction();
            this.sourceScope = sourceScope;
            this.targetId = targetId;
            this.action = action;
            this.targetType = targetType;
            this.namespace = namespace;
            this.businessNo = businessNo;
            this.occurredAtIso = occurredAt.truncatedTo(ChronoUnit.SECONDS).toString();
            this.requireNewSource = requireNewSource;
        }

        public AssetBusinessScope sourceScope() { return sourceScope; }
        public boolean hasSourceKey() { return businessNo != null; }
        public boolean requiresNewSource() { return requireNewSource; }
        public String occurredAtIso() { return occurredAtIso; }

        public boolean matches(String action, String targetType, String targetCode) {
            return this.action.equals(action) && this.targetType.equals(targetType) && Long.toString(targetId).equals(targetCode);
        }

        public com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity claimAuditSource() {
            if (Thread.currentThread() != owner || claimed || !hasSourceKey()) {
                throw new TenantLifecycleFenceException("折旧审计来源不可用");
            }
            claimed = true;
            return new com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity(namespace, businessNo, null);
        }
    }

    private AssetDepreciationBatch requireBatchReadback(AssetBusinessScope scope, AssetDepreciationBatch expected, String status) {
        var row = batchMapper.findBatchRow(scope, expected.batchId());
        if (row == null) throw new TenantLifecycleFenceException("折旧批次读回缺失");
        var written = row.toBatch(scope.getTenantCode(), expected.details());
        boolean amountMatches = expected.totalAmount() == null ? written.totalAmount() == null
            : written.totalAmount() != null && written.totalAmount().compareTo(expected.totalAmount()) == 0;
        if (written.batchId() != expected.batchId() || written.year() != expected.year() || written.month() != expected.month()
            || !java.util.Objects.equals(written.batchNo(), expected.batchNo()) || !status.equals(written.status())
            || written.voucherId() != expected.voucherId() || !java.util.Objects.equals(written.voucherInternalNo(), expected.voucherInternalNo())
            || !java.util.Objects.equals(written.createdAt(), expected.createdAt()) || !amountMatches) {
            throw new TenantLifecycleFenceException("折旧批次状态或凭证关联读回不一致");
        }
        return written;
    }

    private AssetDepreciationPostingResult toResult(AssetDepreciationBatch batch) {
        return new AssetDepreciationPostingResult(batch.batchId(), batch.batchNo(), batch.year(), batch.month(),
            batch.details() == null ? 0 : batch.details().size(), batch.totalAmount(), batch.voucherId(),
            batch.voucherInternalNo(), batch.status(),
            batch.details());
    }

    private void addDebitEntry(
        Map<String, VoucherEntryRequest> entries,
        String subjectCode,
        String departmentCode,
        BigDecimal amount,
        String summary
    ) {
        String key = subjectCode + "|" + departmentCode;
        VoucherEntryRequest current = entries.get(key);
        List<VoucherEntryAuxiliaryRequest> auxiliaries =
            List.of(new VoucherEntryAuxiliaryRequest(DEPARTMENT_DIMENSION, departmentCode));
        if (current == null) {
            entries.put(key, new VoucherEntryRequest(subjectCode, summary, amount, BigDecimal.ZERO, auxiliaries, null));
            return;
        }
        entries.put(key, new VoucherEntryRequest(subjectCode, summary, current.debitAmount().add(amount),
            BigDecimal.ZERO, auxiliaries, current.cashFlowItemKey()));
    }

    private String expenseSubject(String tenantCode, BusinessVoucherTemplate template, String departmentCode) {
        String departmentKey = EXPENSE_KEY + ":\u90e8\u95e8:" + departmentCode;
        String configured = template.subjectMapping().get(departmentKey);
        if (configured != null && !configured.isBlank()) {
            return configured;
        }
        for (AuxiliaryGroupRecord group : departmentGroups(tenantCode, departmentCode)) {
            String groupKey = EXPENSE_KEY + ":\u7ec4\u7ec7\u5c42\u7ea7:" + group.id();
            configured = template.subjectMapping().get(groupKey);
            if (configured != null && !configured.isBlank()) {
                return configured;
            }
            String groupNameKey = EXPENSE_KEY + ":\u7ec4\u7ec7\u5c42\u7ea7:" + group.groupName();
            configured = template.subjectMapping().get(groupNameKey);
            if (configured != null && !configured.isBlank()) {
                return configured;
            }
        }
        return requiredSubject(template, EXPENSE_KEY);
    }

    private String expenseSubject(AssetBusinessScope scope, BusinessVoucherTemplate template, String departmentCode) {
        String configured = template.subjectMapping().get(EXPENSE_KEY + ":部门:" + departmentCode);
        if (configured != null && !configured.isBlank()) return configured;
        Optional<Long> firstGroupId = fixedAuxiliaryReadMapper
            .findValueByCode(scope, DEPARTMENT_DIMENSION, departmentCode)
            .map(value -> value.parentGroupId());
        if (firstGroupId.isPresent()) {
            Map<Long, AuxiliaryGroupRecord> groups = new LinkedHashMap<>();
            fixedAuxiliaryReadMapper.findGroups(scope, DEPARTMENT_DIMENSION)
                .forEach(group -> groups.put(group.id(), group));
            Set<Long> visited = new HashSet<>();
            Long groupId = firstGroupId.get();
            while (groupId != null && visited.add(groupId)) {
                AuxiliaryGroupRecord group = groups.get(groupId);
                if (group == null) break;
                configured = template.subjectMapping().get(EXPENSE_KEY + ":组织层级:" + group.id());
                if (configured == null || configured.isBlank()) {
                    configured = template.subjectMapping().get(EXPENSE_KEY + ":组织层级:" + group.groupName());
                }
                if (configured != null && !configured.isBlank()) return configured;
                groupId = group.parentGroupId();
            }
        }
        return requiredSubject(template, EXPENSE_KEY);
    }

    private List<AuxiliaryGroupRecord> departmentGroups(String tenantCode, String departmentCode) {
        Optional<Long> firstGroupId = auxiliaryRepository
            .findValueByCode(tenantCode, DEPARTMENT_DIMENSION, departmentCode)
            .map(value -> value.parentGroupId());
        if (firstGroupId.isEmpty()) {
            return List.of();
        }
        Map<Long, AuxiliaryGroupRecord> groups = new LinkedHashMap<>();
        auxiliaryRepository.findGroups(tenantCode, DEPARTMENT_DIMENSION)
            .forEach(group -> groups.put(group.id(), group));
        List<AuxiliaryGroupRecord> chain = new ArrayList<>();
        Set<Long> visited = new HashSet<>();
        Long groupId = firstGroupId.get();
        while (groupId != null && visited.add(groupId)) {
            AuxiliaryGroupRecord group = groups.get(groupId);
            if (group == null) {
                break;
            }
            chain.add(group);
            groupId = group.parentGroupId();
        }
        return chain;
    }

    private String requiredSubject(BusinessVoucherTemplate template, String key) {
        String subjectCode = template.subjectMapping().get(key);
        if (subjectCode == null || subjectCode.isBlank()) {
            throw badRequest(4636, "\u56fa\u5b9a\u8d44\u4ea7\u6298\u65e7\u8ba1\u63d0\u6a21\u677f\u7f3a\u5c11\u79d1\u76ee\u914d\u7f6e\uff1a" + key);
        }
        return subjectCode;
    }

    private String summary(AssetDepreciationPostingRequest request) {
        return "\u8ba1\u63d0\u56fa\u5b9a\u8d44\u4ea7\u6298\u65e7 " + periodCode(request.year(), request.month());
    }

    private String periodCode(int year, int month) {
        return year + "-" + String.format("%02d", month);
    }

    private BusinessException badRequest(int code, String message) {
        return new BusinessException(code, message, HttpStatus.BAD_REQUEST);
    }

    private void guardTenant(String tenantCode) {
        if (lifecycleWriteGuard != null) {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }

    private void ensurePeriodWritable(AssetBusinessScope scope, String tenantCode,
        int year, int month, String actionName) {
        if (scope == null) periodService.ensureAccountingMutationAllowed(tenantCode, year, month, actionName);
        else periodService.ensureAccountingMutationAllowed(scope, year, month, actionName);
    }

    private AssetBusinessScope batchWriteScope(String tenantCode) {
        var route = tableRouteService.currentExclusiveWrite();
        if (!tenantCode.equals(route.getTenantCode())) {
            throw new TenantLifecycleFenceException("折旧计提企业与当前身份不一致");
        }
        return tableRouteService.currentAssetBusiness(route, AssetBusinessAction.DEPRECIATION_EXECUTE);
    }

    private AssetBusinessScope adjustmentScope(String tenantCode) {
        var route = tableRouteService.currentExclusiveWrite();
        if (!tenantCode.equals(route.getTenantCode())) {
            throw new TenantLifecycleFenceException("折旧调整企业与当前身份不一致");
        }
        return tableRouteService.currentAssetBusiness(route, AssetBusinessAction.DEPRECIATION_ADJUST);
    }
}
