package com.fms.asset;

import com.fms.audit.AuditService;
import com.fms.audit.TenantAssetFundBusinessAudit;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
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
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AssetDisposalService {
    private static final String BUSINESS_MODULE = "固定资产";
    private static final String TEMPLATE_BUSINESS_TYPE = "资产处置";
    private static final String LINK_BUSINESS_TYPE = "固定资产-资产处置";
    private static final String ACTION = "ASSET_DISPOSAL";
    private static final String AUDIT_ACTION = "固定资产处置";
    private static final String AUDIT_TARGET_TYPE = "固定资产";
    private static final String ASSET_SUBJECT = "固定资产科目";
    private static final String ACCUMULATED_SUBJECT = "累计折旧科目";
    private static final String CLEARING_SUBJECT = "固定资产清理科目";
    private static final String GAIN_LOSS_SUBJECT = "处置损益科目";
    private static final String RECEIPT_SUBJECT = "收款科目";
    private static final String PAYMENT_SUBJECT = "付款科目";

    private final FixedAssetRepository assetRepository;
    private final AssetDisposalRepository disposalRepository;
    private final BusinessVoucherTemplateService templateService;
    private final VoucherService voucherService;
    private final BusinessVoucherLinkService linkService;
    private final AuditService auditService;
    private final AccountingPeriodService periodService;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final TenantTableRouteService routes;
    private TenantAssetFundBusinessAudit moduleAudit;

    public AssetDisposalService(
        FixedAssetRepository assetRepository,
        AssetDisposalRepository disposalRepository,
        BusinessVoucherTemplateService templateService,
        VoucherService voucherService,
        BusinessVoucherLinkService linkService,
        AuditService auditService,
        AccountingPeriodService periodService
    ) {
        this(assetRepository, disposalRepository, templateService, voucherService, linkService, auditService,
            periodService, null);
    }

    public AssetDisposalService(
        FixedAssetRepository assetRepository,
        AssetDisposalRepository disposalRepository,
        BusinessVoucherTemplateService templateService,
        VoucherService voucherService,
        BusinessVoucherLinkService linkService,
        AuditService auditService,
        AccountingPeriodService periodService,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this(assetRepository, disposalRepository, templateService, voucherService, linkService, auditService,
            periodService, lifecycleWriteGuard, null);
    }

    @Autowired
    public AssetDisposalService(
        FixedAssetRepository assetRepository,
        AssetDisposalRepository disposalRepository,
        BusinessVoucherTemplateService templateService,
        VoucherService voucherService,
        BusinessVoucherLinkService linkService,
        AuditService auditService,
        AccountingPeriodService periodService,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService routes
    ) {
        this.assetRepository = assetRepository;
        this.disposalRepository = disposalRepository;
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
    public AssetDisposalResult dispose(long assetId, AssetDisposalRequest request) {
        if (routes == null) guardTenant(request.tenantCode());
        try (AssetBusinessScope scope = disposalScope(request.tenantCode())) {
        if (scope != null) guardTenant(request.tenantCode());
        FixedAsset asset = assetRepository.findById(scope, request.tenantCode(), assetId)
            .orElseThrow(() -> badRequest(4660, "资产卡片不存在"));
        if ("DISPOSED".equals(asset.status())
            || disposalRepository.findByAssetId(scope, request.tenantCode(), assetId).isPresent()) {
            throw badRequest(4661, "已处置资产不能再次处置");
        }
        if (scope == null) {
            periodService.ensureAccountingMutationAllowed(request.tenantCode(), request.disposalDate().getYear(),
                request.disposalDate().getMonthValue(), "资产处置");
        } else {
            periodService.ensureAccountingMutationAllowed(scope, request.disposalDate().getYear(),
                request.disposalDate().getMonthValue(), "资产处置");
        }
        if (request.disposalIncome().compareTo(BigDecimal.ZERO) < 0 || request.disposalExpense().compareTo(BigDecimal.ZERO) < 0) {
            throw badRequest(4662, "处置收入和处置费用不能小于 0");
        }
        BusinessVoucherTemplate template = (scope == null
            ? templateService.match(request.tenantCode(), BUSINESS_MODULE, TEMPLATE_BUSINESS_TYPE,
                Map.of("disposalMethod", request.disposalMethod()))
            : templateService.match(scope, BUSINESS_MODULE, TEMPLATE_BUSINESS_TYPE,
                Map.of("disposalMethod", request.disposalMethod())))
            .orElseThrow(() -> badRequest(4663, "请先配置固定资产处置凭证模板"));
        long disposalId = disposalRepository.nextId(scope);
        String disposalNo = "DSP-" + request.disposalDate().getYear() + String.format("%02d", request.disposalDate().getMonthValue())
            + "-" + String.format("%04d", disposalId);
        BigDecimal originalValue = money(asset.capitalizationValue());
        BigDecimal accumulated = money(asset.accumulatedDepreciation());
        BigDecimal netValue = money(asset.netValue());
        BigDecimal income = money(request.disposalIncome());
        BigDecimal expense = money(request.disposalExpense());
        BigDecimal gainOrLoss = income.subtract(expense).subtract(netValue).setScale(2, RoundingMode.HALF_UP);
        List<VoucherEntryRequest> entries = buildEntries(template, asset, request, netValue, accumulated, originalValue, income, expense, gainOrLoss);
        if (scope != null && moduleAudit == null) throw new IllegalStateException("资产企业审计写入器未装配");
        var audit = scope == null ? null : moduleAudit.beginAsset(scope, AUDIT_ACTION, AUDIT_TARGET_TYPE, Long.toString(assetId));
        VoucherResponse voucher = voucherService.create(new VoucherCreateRequest(
            request.tenantCode(),
            request.disposalDate().getYear(),
            request.disposalDate().getMonthValue(),
            null,
            "记",
            request.disposalDate(),
            summary(asset),
            BUSINESS_MODULE,
            disposalNo,
            entries
        ));
        AssetDisposalRecord saved = disposalRepository.save(scope, new AssetDisposalRecord(
            disposalId,
            request.tenantCode(),
            asset.assetId(),
            asset.assetCode(),
            asset.assetName(),
            disposalNo,
            request.disposalDate(),
            request.disposalMethod(),
            request.disposalReason(),
            originalValue,
            accumulated,
            netValue,
            income,
            expense,
            gainOrLoss,
            voucher.voucherId(),
            voucher.internalNo(),
            "DISPOSED",
            LocalDateTime.now()
        ));
        assetRepository.save(scope, asset.withStatus("DISPOSED"));
        if (scope == null) {
            templateService.createSnapshot(request.tenantCode(), template.templateId(), voucher.voucherId(),
                LINK_BUSINESS_TYPE, saved.disposalId(), Map.of("处置方式", request.disposalMethod(), "资产编码", asset.assetCode()));
            linkService.create(request.tenantCode(), LINK_BUSINESS_TYPE, saved.disposalId(), ACTION, voucher.voucherId());
        } else {
            templateService.createSnapshot(scope, template.templateId(), voucher.voucherId(),
                LINK_BUSINESS_TYPE, saved.disposalId(), Map.of("处置方式", request.disposalMethod(), "资产编码", asset.assetCode()));
            linkService.create(scope, LINK_BUSINESS_TYPE, saved.disposalId(), ACTION, voucher.voucherId());
        }
        if (scope == null) {
            auditService.record(request.tenantCode(), "固定资产处置", "固定资产", Long.toString(asset.assetId()),
                asset.status(), "DISPOSED");
        } else {
            FixedAsset actual = assetRepository.findById(scope, request.tenantCode(), assetId)
                .orElseThrow(AssetDisposalService::invalidDisposalReadback);
            saved = disposalRepository.findById(scope, request.tenantCode(), disposalId)
                .orElseThrow(AssetDisposalService::invalidDisposalReadback);
            var link = linkService.find(scope, LINK_BUSINESS_TYPE, disposalId, ACTION)
                .orElseThrow(AssetDisposalService::invalidDisposalReadback);
            if (!"DISPOSED".equals(actual.status()) || !"DISPOSED".equals(saved.status())
                || actual.assetId() != assetId || saved.assetId() != assetId || saved.disposalId() != disposalId
                || saved.voucherId() != voucher.voucherId() || link.voucherId() != saved.voucherId()
                || !scope.getTenantCode().equals(voucher.tenantCode()) || !BUSINESS_MODULE.equals(voucher.source())
                || !disposalNo.equals(saved.disposalNo()) || !saved.disposalNo().equals(voucher.sourceNo())) {
                throw invalidDisposalReadback();
            }
            var proof = new DisposalCreatedAuditProof(scope, actual.assetId(), voucher.businessNo());
            moduleAudit.appendAssetDisposalSuccess(audit, proof,
                new TenantAssetFundBusinessAudit.Snapshot(asset.status(), null, null),
                new TenantAssetFundBusinessAudit.Snapshot(actual.status(), null, saved.voucherId()));
        }
        return toResult(saved);
        }
    }

    public static final class DisposalCreatedAuditProof {
        private final AssetBusinessScope sourceScope;
        private final Thread owner = Thread.currentThread();
        private final String targetCode;
        private final AuditEventIdentity sourceIdentity;
        private boolean claimed;

        private DisposalCreatedAuditProof(AssetBusinessScope scope, long assetId, String businessNo) {
            if (businessNo == null || businessNo.isBlank()) throw invalidDisposalReadback();
            this.sourceScope = scope;
            this.targetCode = Long.toString(assetId);
            this.sourceIdentity = new AuditEventIdentity("asset.disposal-created.v1", businessNo, null);
        }

        public AssetBusinessScope sourceScope() { return sourceScope; }

        public boolean matches(String actionType, String targetType, String targetCode) {
            return AUDIT_ACTION.equals(actionType) && AUDIT_TARGET_TYPE.equals(targetType)
                && this.targetCode.equals(targetCode);
        }

        public AuditEventIdentity claimAuditSource() {
            if (Thread.currentThread() != owner || claimed) throw invalidDisposalReadback();
            sourceScope.checkCurrentAction();
            claimed = true;
            return sourceIdentity;
        }
    }

    private List<VoucherEntryRequest> buildEntries(
        BusinessVoucherTemplate template,
        FixedAsset asset,
        AssetDisposalRequest request,
        BigDecimal netValue,
        BigDecimal accumulated,
        BigDecimal originalValue,
        BigDecimal income,
        BigDecimal expense,
        BigDecimal gainOrLoss
    ) {
        List<VoucherEntryRequest> entries = new ArrayList<>();
        String summary = summary(asset);
        String clearing = requiredSubject(template, CLEARING_SUBJECT);
        addEntry(entries, clearing, summary, netValue, BigDecimal.ZERO);
        addEntry(entries, requiredSubject(template, ACCUMULATED_SUBJECT), summary, accumulated, BigDecimal.ZERO);
        addEntry(entries, requiredSubject(template, ASSET_SUBJECT), summary, BigDecimal.ZERO, originalValue);
        if (income.compareTo(BigDecimal.ZERO) > 0) {
            addEntry(entries, requiredSubject(template, RECEIPT_SUBJECT), request.disposalReason(), income, BigDecimal.ZERO);
            addEntry(entries, clearing, request.disposalReason(), BigDecimal.ZERO, income);
        }
        if (expense.compareTo(BigDecimal.ZERO) > 0) {
            addEntry(entries, clearing, request.disposalReason(), expense, BigDecimal.ZERO);
            addEntry(entries, requiredSubject(template, PAYMENT_SUBJECT), request.disposalReason(), BigDecimal.ZERO, expense);
        }
        if (gainOrLoss.compareTo(BigDecimal.ZERO) > 0) {
            entries.add(entry(clearing, "结转资产处置收益", gainOrLoss, BigDecimal.ZERO));
            entries.add(entry(requiredSubject(template, GAIN_LOSS_SUBJECT), "结转资产处置收益", BigDecimal.ZERO, gainOrLoss));
        } else if (gainOrLoss.compareTo(BigDecimal.ZERO) < 0) {
            BigDecimal loss = gainOrLoss.abs().setScale(2, RoundingMode.HALF_UP);
            entries.add(entry(requiredSubject(template, GAIN_LOSS_SUBJECT), "结转资产处置损失", loss, BigDecimal.ZERO));
            entries.add(entry(clearing, "结转资产处置损失", BigDecimal.ZERO, loss));
        }
        return entries.stream()
            .filter(entry -> money(entry.debitAmount()).signum() != 0 || money(entry.creditAmount()).signum() != 0)
            .toList();
    }

    private void addEntry(List<VoucherEntryRequest> entries, String subjectCode, String summary, BigDecimal debit, BigDecimal credit) {
        entries.add(entry(subjectCode, summary, debit, credit));
    }

    private VoucherEntryRequest entry(String subjectCode, String summary, BigDecimal debit, BigDecimal credit) {
        return new VoucherEntryRequest(subjectCode, summary, money(debit), money(credit), List.of(), null);
    }

    private AssetDisposalResult toResult(AssetDisposalRecord record) {
        return new AssetDisposalResult(record.disposalId(), record.disposalNo(), record.assetId(), record.assetCode(),
            record.assetName(), record.disposalDate(), record.disposalMethod(), record.originalValue(),
            record.accumulatedDepreciation(), record.netValue(), record.disposalIncome(), record.disposalExpense(),
            record.gainOrLoss(), record.voucherId(), record.voucherInternalNo(), record.status());
    }

    private String requiredSubject(BusinessVoucherTemplate template, String key) {
        String subjectCode = template.subjectMapping().get(key);
        if (subjectCode == null || subjectCode.isBlank()) {
            throw badRequest(4664, "固定资产处置凭证模板缺少科目配置：" + key);
        }
        return subjectCode;
    }

    private String summary(FixedAsset asset) {
        return "处置固定资产：" + asset.assetName();
    }

    private BigDecimal money(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value).setScale(2, RoundingMode.HALF_UP);
    }

    private BusinessException badRequest(int code, String message) {
        return new BusinessException(code, message, HttpStatus.BAD_REQUEST);
    }

    private static IllegalStateException invalidDisposalReadback() {
        return new IllegalStateException("固定资产处置和凭证关联读回不一致");
    }

    private void guardTenant(String tenantCode) {
        if (lifecycleWriteGuard != null) {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }

    private AssetBusinessScope disposalScope(String tenantCode) {
        if (routes == null) return null;
        var route = routes.currentExclusiveWrite();
        if (!tenantCode.equals(route.getTenantCode())) {
            throw new TenantLifecycleFenceException("处置写入企业与当前身份不一致");
        }
        return routes.currentAssetBusiness(route, AssetBusinessAction.DISPOSAL);
    }
}
