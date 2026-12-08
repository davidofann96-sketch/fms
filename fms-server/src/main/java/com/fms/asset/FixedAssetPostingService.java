package com.fms.asset;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fms.audit.AuditService;
import com.fms.audit.TenantAssetFundBusinessAudit;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.businessvoucher.BusinessVoucherLink;
import com.fms.businessvoucher.BusinessVoucherLinkService;
import com.fms.businessvoucher.BusinessVoucherTemplate;
import com.fms.businessvoucher.BusinessVoucherTemplateService;
import com.fms.common.exception.BusinessException;
import com.fms.period.AccountingPeriodService;
import com.fms.subject.AccountingSubjectResponse;
import com.fms.subject.AccountingSubjectService;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AssetBusinessAction;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.voucher.VoucherCreateRequest;
import com.fms.voucher.VoucherEntryAuxiliaryRequest;
import com.fms.voucher.VoucherEntryRequest;
import com.fms.voucher.VoucherResponse;
import com.fms.voucher.VoucherCoreRow;
import com.fms.voucher.VoucherService;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.dao.DataAccessException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.TransactionException;

@Service
public class FixedAssetPostingService {
    private static final String BUSINESS_TYPE = "固定资产-资产入账";
    private static final String ACTION = "ASSET_POSTING";
    private static final String POSTING_AUDIT_ACTION = "资产入账";
    private static final String POSTING_SYNC_AUDIT_ACTION = "同步资产入账凭证";
    private static final String POSTING_AUDIT_TARGET = "固定资产";
    private final FixedAssetService assetService;
    private final FixedAssetReferenceCatalog referenceCatalog;
    private final AccountingSubjectService subjectService;
    private final BusinessVoucherTemplateService templateService;
    private final VoucherService voucherService;
    private final BusinessVoucherLinkService linkService;
    private final AuditService auditService;
    private final PermissionService permissionService;
    private final AccountingPeriodService periodService;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final TenantTableRouteService tableRouteService;
    private TenantAssetFundBusinessAudit moduleAudit;

    public FixedAssetPostingService(
        FixedAssetService assetService,
        FixedAssetReferenceCatalog referenceCatalog,
        AccountingSubjectService subjectService,
        BusinessVoucherTemplateService templateService,
        VoucherService voucherService,
        BusinessVoucherLinkService linkService,
        AuditService auditService,
        PermissionService permissionService,
        AccountingPeriodService periodService
    ) {
        this(assetService, referenceCatalog, subjectService, templateService, voucherService, linkService,
            auditService, permissionService, periodService, null, null);
    }

    public FixedAssetPostingService(
        FixedAssetService assetService,
        FixedAssetReferenceCatalog referenceCatalog,
        AccountingSubjectService subjectService,
        BusinessVoucherTemplateService templateService,
        VoucherService voucherService,
        BusinessVoucherLinkService linkService,
        AuditService auditService,
        PermissionService permissionService,
        AccountingPeriodService periodService,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this(assetService, referenceCatalog, subjectService, templateService, voucherService, linkService,
            auditService, permissionService, periodService, lifecycleWriteGuard, null);
    }

    @Autowired
    public FixedAssetPostingService(
        FixedAssetService assetService,
        FixedAssetReferenceCatalog referenceCatalog,
        AccountingSubjectService subjectService,
        BusinessVoucherTemplateService templateService,
        VoucherService voucherService,
        BusinessVoucherLinkService linkService,
        AuditService auditService,
        PermissionService permissionService,
        AccountingPeriodService periodService,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService tableRouteService
    ) {
        this.assetService = assetService;
        this.referenceCatalog = referenceCatalog;
        this.subjectService = subjectService;
        this.templateService = templateService;
        this.voucherService = voucherService;
        this.linkService = linkService;
        this.auditService = auditService;
        this.permissionService = permissionService;
        this.periodService = periodService;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.tableRouteService = tableRouteService;
    }

    @Autowired
    public void setModuleAudit(TenantAssetFundBusinessAudit moduleAudit) {
        this.moduleAudit = moduleAudit;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FixedAssetPostingPreview preview(long assetId, FixedAssetPostingRequest request) {
        if (tableRouteService == null) return preview(null, assetId, request);
        try (AssetBusinessScope scope = tableRouteService.currentAssetBusiness(request.tenantCode(),
            AssetBusinessAction.POSTING_PREVIEW)) {
            return preview(scope, assetId, request);
        }
    }

    private FixedAssetPostingPreview preview(AssetBusinessScope scope, long assetId,
        FixedAssetPostingRequest request) {
        FixedAsset asset = scope == null ? assetService.detail(request.tenantCode(), assetId)
            : assetService.detail(scope, request.tenantCode(), assetId);
        Map<String, String> businessData = businessData(asset);
        BusinessVoucherTemplate template = (scope == null
            ? templateService.match(request.tenantCode(), "固定资产", "资产入账", businessData)
            : templateService.match(scope, "固定资产", "资产入账", businessData)).orElse(null);
        AssetCategory category = scope == null ? referenceCatalog.category(request.tenantCode(), asset.categoryCode())
            : referenceCatalog.category(scope, asset.categoryCode());
        String assetSubjectCode = mappedSubject(template, "固定资产", category == null ? "" : category.assetSubjectCode());
        String counterpartCode = request.counterpartSubjectCode() == null || request.counterpartSubjectCode().isBlank()
            ? mappedSubject(template, "对方科目", "") : request.counterpartSubjectCode().trim();
        if (assetSubjectCode.isBlank()) throw badRequest(4620, "资产分类未配置固定资产科目");
        if (counterpartCode.isBlank()) throw badRequest(4621, "请选择对方末级科目，或先配置固定资产入账模板");
        int year = asset.capitalizationDate().getYear();
        List<AccountingSubjectResponse> assetSubjects = scope == null ? null
            : subjectService.treeForAssetBusiness(scope, year).subjects();
        AccountingSubjectResponse assetSubject = assetSubjects == null
            ? requireSubject(request.tenantCode(), year, assetSubjectCode)
            : requireSubject(assetSubjects, assetSubjectCode);
        AccountingSubjectResponse counterpart = assetSubjects == null
            ? requireSubject(request.tenantCode(), year, counterpartCode)
            : requireSubject(assetSubjects, counterpartCode);
        String summary = "购入固定资产：" + asset.assetName();
        List<VoucherEntryAuxiliaryRequest> auxiliaries = mappedAuxiliaries(template, asset);
        List<FixedAssetPostingEntry> entries = List.of(
            new FixedAssetPostingEntry(assetSubject.subjectCode(), assetSubject.subjectName(), summary,
                asset.capitalizationValue(), BigDecimal.ZERO, auxiliaries),
            new FixedAssetPostingEntry(counterpart.subjectCode(), counterpart.subjectName(), summary,
                BigDecimal.ZERO, asset.capitalizationValue(), List.of())
        );
        return new FixedAssetPostingPreview(assetId, template == null ? null : template.templateId(),
            template == null ? "手工选择" : template.templateName(), asset.capitalizationDate(), "记", summary, entries, List.of());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FixedAssetPostingStatus confirm(long assetId, FixedAssetPostingRequest request) {
        guardTenant(request.tenantCode(), tableRouteService != null);
        FixedAssetPostingStatus result;
        if (tableRouteService == null) {
            if (linkService.find(request.tenantCode(), BUSINESS_TYPE, assetId, ACTION).isPresent()) {
                throw badRequest(4622, "该资产已生成入账凭证，请勿重复操作");
            }
            FixedAsset asset = assetService.detail(request.tenantCode(), assetId);
            ensurePeriodWritable(null, request.tenantCode(), asset.capitalizationDate().getYear(),
                asset.capitalizationDate().getMonthValue(), "资产入账");
            FixedAssetPostingPreview preview = preview(null, assetId, request);
            VoucherResponse voucher = voucherService.create(toVoucherRequest(asset, preview));
            Map<String, String> businessData = businessData(asset);
            Map<String, String> subjectMapping = Map.of(
                "固定资产", preview.entries().get(0).subjectCode(), "对方科目", preview.entries().get(1).subjectCode()
            );
            if (preview.templateId() == null) {
                templateService.createManualSnapshot(request.tenantCode(), voucher.voucherId(), BUSINESS_TYPE, assetId,
                    subjectMapping, Map.of(), businessData);
            } else {
                templateService.createSnapshot(request.tenantCode(), preview.templateId(), voucher.voucherId(),
                    BUSINESS_TYPE, assetId, businessData);
            }
            linkService.create(request.tenantCode(), BUSINESS_TYPE, assetId, ACTION, voucher.voucherId());
            assetService.updatePostingStatus(request.tenantCode(), assetId, "DRAFT_CREATED");
            auditService.record(request.tenantCode(), "资产入账", "固定资产", Long.toString(assetId), "待入账",
                voucher.internalNo());
            result = status(assetId, request.tenantCode());
        } else {
            try (AssetBusinessScope scope = postingScope(request.tenantCode(), AssetBusinessAction.POSTING_CONFIRM)) {
                result = confirmInScope(scope, assetId, request, null, null, null);
            }
        }
        return result;
    }

    private FixedAssetPostingStatus confirmInScope(AssetBusinessScope scope, long assetId,
        FixedAssetPostingRequest request, TenantBusinessAuditWriter.Context autoAudit,
        AutoPostingFailureIntent failureIntent, FixedAsset preflightAsset) {
        FixedAsset asset = preflightAsset;
        try {
            if (linkService.find(scope, BUSINESS_TYPE, assetId, ACTION).isPresent()) {
                throw badRequest(4622, "该资产已生成入账凭证，请勿重复操作");
            }
            asset = assetService.detail(scope, request.tenantCode(), assetId);
            ensurePeriodWritable(scope, request.tenantCode(), asset.capitalizationDate().getYear(),
                asset.capitalizationDate().getMonthValue(), "资产入账");
            FixedAssetPostingPreview preview = preview(scope, assetId, request);
            var manualAudit = autoAudit == null ? requireModuleAudit().beginAsset(scope, POSTING_AUDIT_ACTION,
                POSTING_AUDIT_TARGET, Long.toString(assetId)) : null;
            VoucherResponse voucher = voucherService.create(toVoucherRequest(asset, preview));
            Map<String, String> businessData = businessData(asset);
            Map<String, String> subjectMapping = Map.of(
                "固定资产", preview.entries().get(0).subjectCode(), "对方科目", preview.entries().get(1).subjectCode()
            );
            if (preview.templateId() == null) {
                templateService.createManualSnapshot(scope, voucher.voucherId(), BUSINESS_TYPE, assetId,
                    subjectMapping, Map.of(), businessData);
            } else {
                templateService.createSnapshot(scope, preview.templateId(), voucher.voucherId(), BUSINESS_TYPE,
                    assetId, businessData);
            }
            linkService.create(scope, BUSINESS_TYPE, assetId, ACTION, voucher.voucherId());
            assetService.updatePostingStatus(scope, request.tenantCode(), assetId, "DRAFT_CREATED");
            FixedAssetPostingStatus result = requireDraftPostingReadback(scope, assetId, request.tenantCode(), voucher.voucherId());
            var before = new TenantAssetFundBusinessAudit.Snapshot(asset.postingStatus(), null, null);
            var after = new TenantAssetFundBusinessAudit.Snapshot(result.postingStatus(), null, result.linkedVoucherId());
            var proof = new PostingVoucherAuditProof(scope, asset, result, voucher, autoAudit != null);
            moduleAudit.appendAssetPostingSuccess(autoAudit == null ? manualAudit : autoAudit, proof, before, after);
            return result;
        } catch (RuntimeException failure) {
            if (autoAudit != null && failureIntent != null) {
                try {
                    failureIntent.capture(autoAudit.toFailureIntent(assetPostingFailureFacts(asset, failure)));
                } catch (RuntimeException intentFailure) {
                    if (intentFailure != failure) failure.addSuppressed(intentFailure);
                }
            }
            throw failure;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FixedAssetPostingStatus status(long assetId, String tenantCode) {
        if (tableRouteService != null) {
            try (AssetBusinessScope scope = tableRouteService.currentAssetBusiness(tenantCode,
                AssetBusinessAction.POSTING_STATUS)) {
                return status(scope, assetId, tenantCode);
            }
        }
        FixedAsset asset = assetService.detail(tenantCode, assetId);
        BusinessVoucherLink link = linkService.find(tenantCode, BUSINESS_TYPE, assetId, ACTION).orElse(null);
        if (link == null) return new FixedAssetPostingStatus(assetId, "PENDING", null, "", "", "",
            false, "NONE", "", null);
        VoucherResponse voucher = voucherService.detail(link.voucherId());
        String postingStatus = switch (voucher.status()) {
            case "草稿" -> "DRAFT_CREATED";
            case "待复核" -> "PENDING_REVIEW";
            case "已审核" -> "REVIEWED";
            case "已记账" -> "POSTED";
            default -> voucher.status();
        };
        return new FixedAssetPostingStatus(assetId, postingStatus, voucher.voucherId(), voucher.internalNo(),
            voucher.formalNo(), voucher.status(), link.manualModified(), link.differenceStatus(),
            templateService.snapshot(voucher.voucherId()).templateName(), voucher.voucherDate());
    }

    private FixedAssetPostingStatus status(AssetBusinessScope scope, long assetId, String tenantCode) {
        FixedAsset asset = assetService.detail(scope, tenantCode, assetId);
        BusinessVoucherLink link = linkService.find(scope, BUSINESS_TYPE, assetId, ACTION).orElse(null);
        if (link == null) return new FixedAssetPostingStatus(assetId, "PENDING", null, "", "", "",
            false, "NONE", "", null);
        VoucherCoreRow.BusinessReference voucher = voucherService.findAssetBusinessVoucherReference(scope,
            link.voucherId());
        String postingStatus = switch (voucher.status) {
            case "草稿" -> "DRAFT_CREATED";
            case "待复核" -> "PENDING_REVIEW";
            case "已审核" -> "REVIEWED";
            case "已记账" -> "POSTED";
            default -> voucher.status;
        };
        return new FixedAssetPostingStatus(assetId, postingStatus, voucher.voucherId, voucher.internalNo,
            voucher.formalNo, voucher.status, link.manualModified(), link.differenceStatus(),
            templateService.snapshot(scope, voucher.voucherId).templateName(), voucher.voucherDate);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FixedAssetPostingStatus synchronize(long assetId, FixedAssetPostingSyncRequest request) {
        guardTenant(request.tenantCode(), true);
        if (tableRouteService == null) {
            return synchronizeInScope(null, assetId, request);
        } else {
            try (AssetBusinessScope scope = postingScope(request.tenantCode(), AssetBusinessAction.POSTING_SYNC)) {
                return synchronizeInScope(scope, assetId, request);
            }
        }
    }

    private FixedAssetPostingStatus synchronizeInScope(AssetBusinessScope scope, long assetId,
        FixedAssetPostingSyncRequest request) {
        BusinessVoucherLink link = (scope == null
            ? linkService.find(request.tenantCode(), BUSINESS_TYPE, assetId, ACTION)
            : linkService.find(scope, BUSINESS_TYPE, assetId, ACTION))
            .orElseThrow(() -> badRequest(4624, "该资产尚未生成入账凭证"));
        VoucherCoreRow.BusinessReference voucher = scope == null ? null
            : voucherService.findAssetBusinessVoucherReference(scope, link.voucherId());
        VoucherResponse legacyVoucher = scope == null ? voucherService.detail(link.voucherId()) : null;
        String voucherStatus = scope == null ? legacyVoucher.status() : voucher.status;
        String voucherInternalNo = scope == null ? legacyVoucher.internalNo() : voucher.internalNo;
        if ("已记账".equals(voucherStatus)) {
            throw badRequest(4625, "关联凭证已记账，请先在凭证管理中按反记账流程处理");
        }
        boolean returnToDraft = "待复核".equals(voucherStatus) || "已审核".equals(voucherStatus);
        if (returnToDraft) {
            permissionService.require("voucher:review");
        } else if (!"草稿".equals(voucherStatus)) {
            throw badRequest(4626, "当前关联凭证状态不允许同步更新：" + voucherStatus);
        }
        if (link.manualModified() && !request.confirmOverwrite()) {
            throw badRequest(4627, "资产信息或关联草稿已发生变更，请确认后再同步更新");
        }
        FixedAsset asset = scope == null ? assetService.detail(request.tenantCode(), assetId)
            : assetService.detail(scope, request.tenantCode(), assetId);
        ensurePeriodWritable(scope, request.tenantCode(), asset.capitalizationDate().getYear(),
            asset.capitalizationDate().getMonthValue(), "同步资产入账凭证");
        String counterpartSubjectCode = request.postingRequest().counterpartSubjectCode();
        if (counterpartSubjectCode == null || counterpartSubjectCode.isBlank()) {
            counterpartSubjectCode = (scope == null ? templateService.snapshot(legacyVoucher.voucherId())
                : templateService.snapshot(scope, link.voucherId())).subjectMapping().getOrDefault("对方科目", "");
        }
        FixedAssetPostingPreview preview = preview(scope, assetId,
            new FixedAssetPostingRequest(request.tenantCode(), counterpartSubjectCode));
        var audit = scope == null ? null : requireModuleAudit().beginAsset(scope, POSTING_SYNC_AUDIT_ACTION, POSTING_AUDIT_TARGET,
            Long.toString(assetId));
        if (returnToDraft) voucherService.returnToDraft(link.voucherId());
        VoucherResponse updatedVoucher = voucherService.updateFromBusiness(link.voucherId(), toVoucherRequest(asset, preview));
        BusinessVoucherLink writtenLink = scope == null ? linkService.synchronize(link) : linkService.synchronize(scope, link);
        if (scope == null) assetService.updatePostingStatus(request.tenantCode(), assetId, "DRAFT_CREATED");
        else assetService.updatePostingStatus(scope, request.tenantCode(), assetId, "DRAFT_CREATED");
        FixedAssetPostingStatus result = scope == null ? status(assetId, request.tenantCode())
            : requireDraftPostingReadback(scope, assetId, request.tenantCode(), link.voucherId());
        if (scope == null) {
            auditService.record(request.tenantCode(), "同步资产入账凭证", "固定资产", Long.toString(assetId),
                link.differenceStatus(), voucherInternalNo);
        } else {
            if (result.manualModified() || !"NONE".equals(result.differenceStatus())
                || !Long.valueOf(updatedVoucher.voucherId()).equals(result.linkedVoucherId())
                || !Objects.equals(updatedVoucher.internalNo(), result.internalNo())
                || !Objects.equals(updatedVoucher.status(), result.voucherStatus())) {
                throw new IllegalStateException("同步资产入账凭证关联读回不一致");
            }
            audit.appendAssetPostingSync(new PostingSyncAuditProof(scope, asset, link, writtenLink, voucherStatus, result));
        }
        return result;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public void autoGenerateOnSave(FixedAssetCreatedEvent event, AutoPostingFailureIntent failureIntent) {
        guardTenant(event.tenantCode(), tableRouteService != null);
        FixedAsset asset = assetService.detail(event.tenantCode(), event.assetId());
        BusinessVoucherTemplate template = templateService
            .match(event.tenantCode(), "固定资产", "资产入账", businessData(asset))
            .orElse(null);
        if (template == null || !template.autoGenerateOnSave()) return;
        permissionService.require("voucher:create");
        if (tableRouteService == null || moduleAudit == null) {
            throw new IllegalStateException("资产保存自动制证企业审计能力未装配");
        }
        FixedAssetPostingRequest request = new FixedAssetPostingRequest(event.tenantCode(), "");
        try (AssetBusinessScope scope = postingScope(event.tenantCode(), AssetBusinessAction.POSTING_CONFIRM)) {
            TenantBusinessAuditWriter.Context audit = moduleAudit.beginAssetSaveAutoPosting(scope, event.assetId());
            confirmInScope(scope, event.assetId(), request, audit, failureIntent, asset);
        }
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void recordAutoGenerateFailure(TenantBusinessAuditWriter.FailureIntent failureIntent) {
        if (moduleAudit == null) throw new IllegalStateException("资产保存自动制证企业审计能力未装配");
        moduleAudit.appendAssetSaveAutoPostingFailure(failureIntent);
    }

    static final class AutoPostingFailureIntent {
        private TenantBusinessAuditWriter.FailureIntent intent;

        void capture(TenantBusinessAuditWriter.FailureIntent intent) {
            if (intent == null || this.intent != null) {
                throw new IllegalStateException("资产保存自动制证失败审计意图无效");
            }
            this.intent = intent;
        }

        TenantBusinessAuditWriter.FailureIntent take() {
            TenantBusinessAuditWriter.FailureIntent intent = this.intent;
            this.intent = null;
            return intent;
        }
    }

    private VoucherCreateRequest toVoucherRequest(FixedAsset asset, FixedAssetPostingPreview preview) {
        LocalDate date = preview.voucherDate();
        List<VoucherEntryRequest> entries = preview.entries().stream().map(entry -> new VoucherEntryRequest(
            entry.subjectCode(), entry.summary(), entry.debitAmount(), entry.creditAmount(), entry.auxiliaries(), null
        )).toList();
        return new VoucherCreateRequest(asset.tenantCode(), date.getYear(), date.getMonthValue(), null,
            preview.voucherType(), date, preview.summary(), "固定资产", asset.assetCode(), entries);
    }

    private Map<String, String> businessData(FixedAsset asset) {
        Map<String, String> data = new LinkedHashMap<>();
        data.put("资产分类", asset.categoryCode());
        asset.dimensionsOrEmpty().forEach((code, value) -> data.put(code.equals("DEPARTMENT") ? "部门" : code, value));
        data.put("资产编码", asset.assetCode());
        data.put("入账价值", asset.capitalizationValue().toPlainString());
        return Map.copyOf(data);
    }

    private TenantAssetFundBusinessAudit requireModuleAudit() {
        if (moduleAudit == null) throw new IllegalStateException("资产企业审计写入器未装配");
        return moduleAudit;
    }

    private FixedAssetPostingStatus requireDraftPostingReadback(AssetBusinessScope scope, long assetId, String tenantCode, long voucherId) {
        FixedAsset storedAsset = assetService.detail(scope, tenantCode, assetId);
        FixedAssetPostingStatus actual = status(scope, assetId, tenantCode);
        if (!"DRAFT_CREATED".equals(storedAsset.postingStatus()) || !"DRAFT_CREATED".equals(actual.postingStatus())
            || !Long.valueOf(voucherId).equals(actual.linkedVoucherId())) {
            throw new IllegalStateException("固定资产入账状态或凭证关联读回不一致");
        }
        return actual;
    }

    /** 仅在入账状态和关联读回后绑定本次新凭证，保留原手工或保存后自动用途。 */
    public static final class PostingVoucherAuditProof {
        private final AssetBusinessScope sourceScope;
        private final String targetCode;
        private final boolean saveAutoPosting;
        private final AuditEventIdentity sourceIdentity;
        private boolean claimed;

        private PostingVoucherAuditProof(AssetBusinessScope scope, FixedAsset asset, FixedAssetPostingStatus written,
            VoucherResponse voucher, boolean saveAutoPosting) {
            scope.checkCurrentAction();
            String businessNo = voucher.businessNo();
            String assetCode = asset.assetCode() == null ? "" : asset.assetCode().trim();
            if (written.assetId() <= 0 || written.assetId() != asset.assetId() || voucher.voucherId() <= 0
                || !Long.valueOf(voucher.voucherId()).equals(written.linkedVoucherId())
                || !scope.getTenantCode().equals(voucher.tenantCode()) || !POSTING_AUDIT_TARGET.equals(voucher.source())
                || !assetCode.equals(voucher.sourceNo())
                || businessNo == null || businessNo.isBlank() || businessNo.length() > 64
                || !StandardCharsets.US_ASCII.newEncoder().canEncode(businessNo)) {
                throw new TenantLifecycleFenceException("资产入账新凭证来源不可核");
            }
            this.sourceScope = scope;
            this.targetCode = Long.toString(written.assetId());
            this.saveAutoPosting = saveAutoPosting;
            this.sourceIdentity = new AuditEventIdentity("asset.posting-voucher-created.v1", businessNo, null);
        }

        public AssetBusinessScope sourceScope() { return sourceScope; }

        public boolean matches(String actionType, String targetType, String targetCode, boolean saveAutoPosting) {
            return this.saveAutoPosting == saveAutoPosting && POSTING_AUDIT_ACTION.equals(actionType)
                && POSTING_AUDIT_TARGET.equals(targetType) && this.targetCode.equals(targetCode);
        }

        public AuditEventIdentity claimAuditSource() {
            if (claimed) throw new TenantLifecycleFenceException("资产入账凭证审计来源已使用");
            sourceScope.checkCurrentAction();
            claimed = true;
            return sourceIdentity;
        }
    }

    /** 同步成功事件只能引用本次写入并核对的原关联和新修订。 */
    public static final class PostingSyncAuditProof {
        private final AssetBusinessScope sourceScope;
        private final String targetCode, beforeSnapshot, afterSnapshot;
        private final AuditEventIdentity sourceIdentity;
        private boolean claimed;

        private PostingSyncAuditProof(AssetBusinessScope scope, FixedAsset asset, BusinessVoucherLink before,
            BusinessVoucherLink written, String previousVoucherStatus, FixedAssetPostingStatus result) {
            scope.checkCurrentAction();
            if (!scope.getTenantCode().equals(asset.tenantCode()) || !scope.getTenantCode().equals(written.tenantCode())
                || asset.assetId() <= 0 || asset.assetId() != result.assetId() || asset.assetId() != written.businessId()
                || !BUSINESS_TYPE.equals(written.businessType()) || !ACTION.equals(written.businessAction())
                || !Long.valueOf(written.voucherId()).equals(result.linkedVoucherId())
                || !written.hasSynchronizedRevisionFrom(before)) {
                throw new TenantLifecycleFenceException("资产入账凭证同步审计来源与实际关联不一致");
            }
            sourceScope = scope;
            targetCode = Long.toString(asset.assetId());
            beforeSnapshot = synchronizationSnapshot(before, previousVoucherStatus);
            afterSnapshot = synchronizationSnapshot(written, result.voucherStatus());
            sourceIdentity = new AuditEventIdentity("asset.posting-link-synchronized.v1",
                written.linkId() + ":" + written.businessRevision(), null);
        }

        private static String synchronizationSnapshot(BusinessVoucherLink link, String status) {
            return JsonNodeFactory.instance.objectNode().put("status", status)
                .put("voucherId", Long.toString(link.voucherId())).put("linkId", Long.toString(link.linkId()))
                .put("linkStatus", link.linkStatus()).put("differenceStatus", link.differenceStatus())
                .put("businessRevision", Long.toString(link.businessRevision()))
                .put("voucherRevision", Long.toString(link.voucherRevision())).toString();
        }

        public AssetBusinessScope sourceScope() { return sourceScope; }
        public String beforeSnapshot() { return beforeSnapshot; }
        public String afterSnapshot() { return afterSnapshot; }

        public boolean matches(String actionType, String targetType, String targetCode) {
            return POSTING_SYNC_AUDIT_ACTION.equals(actionType) && POSTING_AUDIT_TARGET.equals(targetType)
                && this.targetCode.equals(targetCode);
        }

        public AuditEventIdentity claimAuditSource() {
            if (claimed) throw new TenantLifecycleFenceException("资产入账同步审计来源已使用");
            sourceScope.checkCurrentAction();
            claimed = true;
            return sourceIdentity;
        }
    }

    private TenantBusinessAuditWriter.FailureFacts assetPostingFailureFacts(FixedAsset asset, Throwable failure) {
        TenantBusinessAuditWriter.PeriodFacts period = asset == null
            ? new TenantBusinessAuditWriter.UnavailablePeriodFacts(TenantBusinessAuditWriter.FactAvailability.NOT_QUERIED)
            : asset.capitalizationDate() == null
                ? new TenantBusinessAuditWriter.UnavailablePeriodFacts(TenantBusinessAuditWriter.FactAvailability.ABSENT)
                : new TenantBusinessAuditWriter.FixedAssetPostingPeriodFacts(
                    asset.capitalizationDate().getYear(), asset.capitalizationDate().getMonthValue());
        TenantBusinessAuditWriter.OriginalStateFacts originalState = asset == null
            ? new TenantBusinessAuditWriter.UnavailableOriginalStateFacts(
                TenantBusinessAuditWriter.FactAvailability.NOT_QUERIED)
            : new TenantBusinessAuditWriter.FixedAssetPostingStateFacts(asset.postingStatus());
        return new TenantBusinessAuditWriter.FailureFacts(period, originalState,
            new TenantBusinessAuditWriter.FixedAssetPostingProposalFacts(), safeFailureCode(failure));
    }

    private TenantBusinessAuditWriter.SafeFailureCode safeFailureCode(Throwable failure) {
        if (failure instanceof DataAccessException || failure instanceof TransactionException) {
            return TenantBusinessAuditWriter.InternalFailureCategory.ROLLED_BACK_STORAGE_FAILURE;
        }
        if (failure instanceof BusinessException business) {
            try {
                return TenantBusinessAuditWriter.PublicBusinessCode.fromCode(business.code());
            } catch (IllegalArgumentException ignored) {
                return TenantBusinessAuditWriter.InternalFailureCategory.STATE_INTEGRITY_REJECTED;
            }
        }
        return TenantBusinessAuditWriter.InternalFailureCategory.STATE_INTEGRITY_REJECTED;
    }

    private List<VoucherEntryAuxiliaryRequest> mappedAuxiliaries(BusinessVoucherTemplate template, FixedAsset asset) {
        if (template == null) return List.of();
        return template.dimensionMapping().entrySet().stream()
            .filter(entry -> asset.dimensionsOrEmpty().containsKey(entry.getKey()))
            .map(entry -> new VoucherEntryAuxiliaryRequest(entry.getValue(), asset.dimensionsOrEmpty().get(entry.getKey())))
            .toList();
    }

    private String mappedSubject(BusinessVoucherTemplate template, String role, String fallback) {
        return template == null ? fallback : template.subjectMapping().getOrDefault(role, fallback);
    }

    private AccountingSubjectResponse requireSubject(String tenantCode, int year, String code) {
        AccountingSubjectResponse subject = subjectService.find(tenantCode, year, code);
        return requireEnabledLeafSubject(subject, code);
    }

    private AccountingSubjectResponse requireSubject(List<AccountingSubjectResponse> subjects, String code) {
        AccountingSubjectResponse subject = subjects.stream()
            .filter(candidate -> candidate.subjectCode().equals(code))
            .findFirst()
            .orElseThrow(() -> new BusinessException(2004, "科目不存在", HttpStatus.NOT_FOUND));
        return requireEnabledLeafSubject(subject, code);
    }

    private AccountingSubjectResponse requireEnabledLeafSubject(AccountingSubjectResponse subject, String code) {
        if (!subject.enabled() || !subject.leaf()) throw badRequest(4623, "请选择已启用末级科目：" + code);
        return subject;
    }

    private BusinessException badRequest(int code, String message) {
        return new BusinessException(code, message, HttpStatus.BAD_REQUEST);
    }

    private void ensurePeriodWritable(AssetBusinessScope scope, String tenantCode,
        int year, int month, String actionName) {
        if (scope == null) periodService.ensureAccountingMutationAllowed(tenantCode, year, month, actionName);
        else periodService.ensureAccountingMutationAllowed(scope, year, month, actionName);
    }

    private AssetBusinessScope postingScope(String tenantCode, AssetBusinessAction action) {
        var route = tableRouteService.currentExclusiveWrite();
        if (!tenantCode.equals(route.getTenantCode())) {
            throw new TenantLifecycleFenceException("固定资产入账企业与当前身份不一致");
        }
        return tableRouteService.currentAssetBusiness(route, action);
    }

    /** 制证及同步会进入凭证写入，须在外层首次取得排他生命周期锁。 */
    private void guardTenant(String tenantCode, boolean exclusive) {
        if (lifecycleWriteGuard != null) {
            if (exclusive) lifecycleWriteGuard.lockForExclusiveEnabledTenant(tenantCode);
            else lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }
}
