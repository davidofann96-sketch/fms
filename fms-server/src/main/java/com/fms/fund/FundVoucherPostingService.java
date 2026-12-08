package com.fms.fund;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.businessvoucher.BusinessVoucherLinkService;
import com.fms.audit.AuditService;
import com.fms.audit.TenantAssetFundBusinessAudit;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.businessvoucher.BusinessVoucherTemplate;
import com.fms.businessvoucher.BusinessVoucherTemplateService;
import com.fms.common.exception.BusinessException;
import com.fms.businessvoucher.BusinessVoucherLink;
import com.fms.period.AccountingPeriodService;
import com.fms.subject.AccountingSubjectResponse;
import com.fms.subject.AccountingSubjectService;
import com.fms.voucher.VoucherCreateRequest;
import com.fms.voucher.VoucherCoreRow;
import com.fms.voucher.VoucherEntryRequest;
import com.fms.voucher.VoucherResponse;
import com.fms.voucher.VoucherService;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.FundBusinessAction;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.ScheduledTaskScope;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.time.temporal.ChronoUnit;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

@Service
public class FundVoucherPostingService {
    private static final ObjectMapper AUDIT_JSON = new ObjectMapper();
    private static final String MODULE = "资金管理";
    private static final String ACTION = "FUND_POSTING";
    private static final String VOUCHER_CREATED_AUDIT_ACTION = "资金流水生成凭证";
    private static final String VOUCHER_LINK_AUDIT_ACTION = "资金流水关联已有凭证";
    private static final String VOUCHER_UNLINK_AUDIT_ACTION = "资金流水解除已有凭证关联";
    private static final String VOUCHER_SYNC_AUDIT_ACTION = "同步资金流水关联凭证";
    private static final String FUND_TRANSACTION_AUDIT_TARGET = "资金流水";

    private final FundRepository repository;
    private final AccountingSubjectService subjectService;
    private final BusinessVoucherTemplateService templateService;
    private final VoucherService voucherService;
    private final BusinessVoucherLinkService linkService;
    private final AccountingPeriodService periodService;
    private final AuditService auditService;
    private final PermissionService permissionService;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final TenantTableRouteService tableRoutes;
    private final FundService fundService;
    private TenantAssetFundBusinessAudit moduleAudit;

    public FundVoucherPostingService(
        FundRepository repository,
        AccountingSubjectService subjectService,
        BusinessVoucherTemplateService templateService,
        VoucherService voucherService,
        BusinessVoucherLinkService linkService,
        AccountingPeriodService periodService
    ) {
        this(repository, subjectService, templateService, voucherService, linkService, periodService,
            null, null, null, null, null);
    }

    public FundVoucherPostingService(
        FundRepository repository,
        AccountingSubjectService subjectService,
        BusinessVoucherTemplateService templateService,
        VoucherService voucherService,
        BusinessVoucherLinkService linkService,
        AccountingPeriodService periodService,
        AuditService auditService,
        PermissionService permissionService
    ) {
        this(repository, subjectService, templateService, voucherService, linkService, periodService,
            auditService, permissionService, null, null, null);
    }

    public FundVoucherPostingService(
        FundRepository repository,
        AccountingSubjectService subjectService,
        BusinessVoucherTemplateService templateService,
        VoucherService voucherService,
        BusinessVoucherLinkService linkService,
        AccountingPeriodService periodService,
        AuditService auditService,
        PermissionService permissionService,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this.repository = repository;
        this.subjectService = subjectService;
        this.templateService = templateService;
        this.voucherService = voucherService;
        this.linkService = linkService;
        this.periodService = periodService;
        this.auditService = auditService;
        this.permissionService = permissionService;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.tableRoutes = null;
        this.fundService = null;
    }

    @Autowired
    public FundVoucherPostingService(
        FundRepository repository,
        AccountingSubjectService subjectService,
        BusinessVoucherTemplateService templateService,
        VoucherService voucherService,
        BusinessVoucherLinkService linkService,
        AccountingPeriodService periodService,
        AuditService auditService,
        PermissionService permissionService,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService tableRoutes,
        FundService fundService
    ) {
        this.repository = repository;
        this.subjectService = subjectService;
        this.templateService = templateService;
        this.voucherService = voucherService;
        this.linkService = linkService;
        this.periodService = periodService;
        this.auditService = auditService;
        this.permissionService = permissionService;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.tableRoutes = tableRoutes;
        this.fundService = fundService;
    }

    @Autowired
    public void setModuleAudit(TenantAssetFundBusinessAudit moduleAudit) {
        this.moduleAudit = moduleAudit;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FundVoucherPreview preview(String transactionNo, FundVoucherPostingRequest request) {
        try (FundBusinessScope scope = readScope(request.tenantCode(), FundBusinessAction.VOUCHER_PREVIEW)) {
            FundTransaction transaction = requireTransaction(scope, request.tenantCode(), transactionNo, true);
            if (generated(transaction)) {
                throw badRequest(4741, "该资金流水已生成凭证，请勿重复生成");
            }
            return previewTransaction(scope, transaction, request);
        }
    }

    private FundVoucherPreview previewTransaction(FundBusinessScope scope, FundTransaction transaction,
        FundVoucherPostingRequest request) {
        BusinessVoucherTemplate template = (scope == null
            ? templateService.match(request.tenantCode(), MODULE, transaction.businessType(), businessData(transaction))
            : templateService.match(scope, MODULE, transaction.businessType(), businessData(transaction))).orElse(null);
        List<FundVoucherPreviewEntry> entries = switch (transaction.businessType()) {
            case "收款" -> receiptEntries(scope, transaction, request, template);
            case "付款" -> paymentEntries(scope, transaction, request, template);
            case "内部转账" -> transferEntries(scope, transaction);
            default -> throw badRequest(4742, "资金流水业务类型不正确");
        };
        return new FundVoucherPreview(
            transaction.transactionNo(),
            transaction.businessType(),
            template == null ? null : template.templateId(),
            template == null ? "手工选择" : template.templateName(),
            transaction.transactionDate(),
            "记",
            transaction.summary(),
            entries,
            List.of()
        );
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public FundVoucherPostingStatus confirm(String transactionNo, FundVoucherPostingRequest request) {
        return confirmInCurrentTransaction(transactionNo, request, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public FundVoucherPostingStatus confirm(String transactionNo, FundVoucherPostingRequest request,
        Consumer<FundVoucherPostingStatus> taskCompletion) {
        return confirmInCurrentTransaction(transactionNo, request, taskCompletion);
    }

    private FundVoucherPostingStatus confirmInCurrentTransaction(String transactionNo,
        FundVoucherPostingRequest request, Consumer<FundVoucherPostingStatus> taskCompletion) {
        try (FundBusinessScope scope = writableScope(request.tenantCode(), FundBusinessAction.VOUCHER_CONFIRM)) {
            guard(request.tenantCode());
            return confirm(scope, transactionNo, request, null, taskCompletion);
        }
    }

    FundVoucherPostingStatus confirm(FundBusinessScope scope, String transactionNo, FundVoucherPostingRequest request) {
        return confirm(scope, transactionNo, request, null, null);
    }

    FundVoucherPostingStatus confirmForScheduled(ScheduledTaskScope scheduled, FundBusinessScope scope,
        String transactionNo, FundVoucherPostingRequest request) {
        if (scheduled == null || scope == null || !scheduled.getTenantCode().equals(scope.getTenantCode())) {
            throw new IllegalArgumentException("定时资金制证企业业务作用域不一致");
        }
        return confirm(scope, transactionNo, request, scheduled, null);
    }

    private FundVoucherPostingStatus confirm(FundBusinessScope scope, String transactionNo,
        FundVoucherPostingRequest request, ScheduledTaskScope scheduled,
        Consumer<FundVoucherPostingStatus> taskCompletion) {
        FundTransaction transaction = requireTransaction(scope, request.tenantCode(), transactionNo, true);
        if (scheduled != null && !scheduled.getPeriod().equals(
            java.time.YearMonth.of(transaction.year(), transaction.month()))) {
            throw new IllegalArgumentException("定时资金制证流水与任务期间不一致");
        }
        if (generated(transaction)) throw badRequest(4741, "该资金流水已生成凭证，请勿重复生成");
        if (!candidates(scope, transaction).isEmpty()) {
            throw badRequest(4762, "存在已有凭证候选，请先确认关联或核实候选不属于本业务，禁止直接生成第二张凭证");
        }
        ensurePeriod(scope, transaction.tenantCode(), transaction.year(), transaction.month(), "资金生成凭证");
        FundVoucherPreview preview = previewTransaction(scope, transaction, request);
        var audit = scheduled == null ? beginPostingAudit(scope, VOUCHER_CREATED_AUDIT_ACTION, transaction) : null;
        VoucherResponse voucher = scheduled == null ? voucherService.create(toVoucherRequest(transaction, preview))
            : voucherService.createForScheduled(scheduled, toVoucherRequest(transaction, preview));
        Map<String, String> subjectMapping = new LinkedHashMap<>();
        if ("内部转账".equals(transaction.businessType())) {
            subjectMapping.put("转入资金科目", preview.entries().get(0).subjectCode());
            subjectMapping.put("转出资金科目", preview.entries().get(1).subjectCode());
        } else {
            subjectMapping.put("资金科目", "收款".equals(transaction.businessType())
                ? preview.entries().get(0).subjectCode() : preview.entries().get(1).subjectCode());
            subjectMapping.put("对方科目", "收款".equals(transaction.businessType())
                ? preview.entries().get(1).subjectCode() : preview.entries().get(0).subjectCode());
        }
        if (preview.templateId() == null) {
            if (scope == null) {
                templateService.createManualSnapshot(request.tenantCode(), voucher.voucherId(), businessType(transaction),
                    transaction.transactionId(), subjectMapping, Map.of(), businessData(transaction));
            } else {
                templateService.createManualSnapshot(scope, voucher.voucherId(), businessType(transaction),
                    transaction.transactionId(), subjectMapping, Map.of(), businessData(transaction));
            }
        } else {
            if (scope == null) {
                templateService.createSnapshot(request.tenantCode(), preview.templateId(), voucher.voucherId(),
                    businessType(transaction), transaction.transactionId(), businessData(transaction));
            } else {
                templateService.createSnapshot(scope, preview.templateId(), voucher.voucherId(),
                    businessType(transaction), transaction.transactionId(), businessData(transaction));
            }
        }
        BusinessVoucherLink createdLink = scope == null
            ? linkService.create(request.tenantCode(), businessType(transaction), transaction.transactionId(), ACTION, voucher.voucherId())
            : linkService.create(scope, businessType(transaction), transaction.transactionId(), ACTION, voucher.voucherId());
        FundTransaction generated = withVoucher(transaction, voucher.internalNo());
        saveTransaction(scope, generated);
        FundTransaction written = audit == null ? generated : requireWrittenTransaction(scope, generated);
        BusinessVoucherLink writtenLink = audit == null ? createdLink : requireWrittenLink(scope, written, createdLink);
        if (audit != null) verifyWrittenVoucher(scope, writtenLink, voucher.status(), voucher.internalNo());
        FundVoucherPostingStatus result = new FundVoucherPostingStatus(transaction.transactionNo(), "已生成凭证",
            voucher.voucherId(), voucher.internalNo(), voucher.status(), voucher.voucherDate());
        if (taskCompletion != null) taskCompletion.accept(result);
        if (audit != null) {
            var proof = new VoucherCreatedAuditProof(scope, transaction, written, writtenLink, voucher);
            audit.appendFundVoucherCreated(proof, postingAuditSnapshot(transaction, null, null),
                postingAuditSnapshot(written, writtenLink, voucher.status()));
        } else if (scheduled == null && auditService != null) {
            auditService.record(request.tenantCode(), "资金流水生成凭证", "资金流水", transaction.transactionNo(),
                "未生成", voucher.internalNo());
        }
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FundVoucherPostingStatus status(String transactionNo, String tenantCode) {
        try (FundBusinessScope scope = readScope(tenantCode, FundBusinessAction.VOUCHER_STATUS)) {
            return status(scope, transactionNo, tenantCode);
        }
    }

    private FundVoucherPostingStatus status(FundBusinessScope scope, String transactionNo, String tenantCode) {
        FundTransaction transaction = requireTransaction(scope, tenantCode, transactionNo, false);
        BusinessVoucherLink link = (scope == null
            ? linkService.find(tenantCode, businessType(transaction), transaction.transactionId(), ACTION)
            : linkService.find(scope, businessType(transaction), transaction.transactionId(), ACTION))
            .orElse(null);
        if (link == null) {
            return new FundVoucherPostingStatus(transactionNo, "未生成凭证", 0, "", "", transaction.transactionDate());
        }
        if (scope == null) {
            VoucherResponse voucher = voucherService.detail(link.voucherId());
            return new FundVoucherPostingStatus(transactionNo, link.differenceStatus(), voucher.voucherId(),
                voucher.internalNo(), voucher.status(), voucher.voucherDate());
        }
        VoucherCoreRow.BusinessReference voucher = voucherService.findFundBusinessVoucherStatus(scope,
            link.voucherId());
        return new FundVoucherPostingStatus(transactionNo, link.differenceStatus(), voucher.voucherId,
            voucher.internalNo, voucher.status, voucher.voucherDate);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<FundVoucherCandidate> candidates(String transactionNo, String tenantCode) {
        try (FundBusinessScope scope = readScope(tenantCode, FundBusinessAction.VOUCHER_CANDIDATE)) {
            FundTransaction transaction = requireTransaction(scope, tenantCode, transactionNo, false);
            return candidates(scope, transaction);
        }
    }

    private List<FundVoucherCandidate> candidates(FundBusinessScope scope, FundTransaction transaction) {
        if (generated(transaction)) return List.of();
        if (scope == null) {
            return voucherService.list(transaction.tenantCode(), transaction.year(), transaction.month()).stream()
                .filter(voucher -> voucher.totalDebit().compareTo(voucher.totalCredit()) == 0)
                .filter(voucher -> voucher.totalDebit().compareTo(transaction.amount()) == 0)
                .filter(voucher -> Math.abs(ChronoUnit.DAYS.between(voucher.voucherDate(), transaction.transactionDate())) <= 3)
                .filter(voucher -> linkService.findByVoucherId(voucher.voucherId()).isEmpty())
                .map(voucher -> new FundVoucherCandidate(voucher.voucherId(), voucher.internalNo(), voucher.voucherDate(),
                    voucher.summary(), voucher.status(), voucher.totalDebit(), matchReasons(transaction, voucher)))
                .toList();
        }
        return voucherService.findFundBusinessVoucherCandidates(scope, transaction.year(), transaction.month()).stream()
            .filter(voucher -> voucher.totalDebit.compareTo(voucher.totalCredit) == 0)
            .filter(voucher -> voucher.totalDebit.compareTo(transaction.amount()) == 0)
            .filter(voucher -> Math.abs(ChronoUnit.DAYS.between(voucher.voucherDate, transaction.transactionDate())) <= 3)
            .filter(voucher -> linkService.findByVoucherId(scope, voucher.voucherId).isEmpty())
            .map(voucher -> new FundVoucherCandidate(voucher.voucherId, voucher.internalNo, voucher.voucherDate,
                voucher.summary, voucher.status, voucher.totalDebit, matchReasons(transaction, voucher)))
            .toList();
    }

    List<FundVoucherCandidate> candidatesForScheduled(ScheduledTaskScope scheduled, FundBusinessScope scope,
        FundTransaction transaction) {
        if (scheduled == null || scope == null || transaction == null
            || !scheduled.getTenantCode().equals(scope.getTenantCode())
            || !scheduled.getTenantCode().equals(transaction.tenantCode())
            || !scheduled.getPeriod().equals(java.time.YearMonth.of(transaction.year(), transaction.month()))) {
            throw new IllegalArgumentException("定时资金候选查询企业或期间不一致");
        }
        if (generated(transaction)) return List.of();
        return voucherService.listForScheduled(scheduled, transaction.year(), transaction.month()).stream()
            .filter(voucher -> voucher.totalDebit().compareTo(voucher.totalCredit()) == 0)
            .filter(voucher -> voucher.totalDebit().compareTo(transaction.amount()) == 0)
            .filter(voucher -> Math.abs(ChronoUnit.DAYS.between(voucher.voucherDate(), transaction.transactionDate())) <= 3)
            .filter(voucher -> linkService.findByVoucherId(scope, voucher.voucherId()).isEmpty())
            .map(voucher -> new FundVoucherCandidate(voucher.voucherId(), voucher.internalNo(), voucher.voucherDate(),
                voucher.summary(), voucher.status(), voucher.totalDebit(), matchReasons(transaction, voucher)))
            .toList();
    }

    @Transactional
    public FundVoucherPostingStatus linkExisting(String transactionNo, String tenantCode, long voucherId,
        String confirmationBasis) {
        try (FundBusinessScope scope = writableScope(tenantCode, FundBusinessAction.VOUCHER_LINK)) {
            guard(tenantCode);
            FundTransaction transaction = requireTransaction(scope, tenantCode, transactionNo, false);
            if (generated(transaction)) throw badRequest(4741, "该资金流水已关联凭证，请勿重复操作");
            VoucherResponse legacyVoucher = scope == null ? voucherService.detail(voucherId) : null;
            VoucherCoreRow.BusinessReference voucher = scope == null ? null
                : voucherService.findFundBusinessVoucherForLink(scope, voucherId);
            int voucherYear = scope == null ? legacyVoucher.year() : voucher.year;
            int voucherMonth = scope == null ? legacyVoucher.month() : voucher.month;
            BigDecimal totalDebit = scope == null ? legacyVoucher.totalDebit() : voucher.totalDebit;
            BigDecimal totalCredit = scope == null ? legacyVoucher.totalCredit() : voucher.totalCredit;
            String internalNo = scope == null ? legacyVoucher.internalNo() : voucher.internalNo;
            String voucherStatus = scope == null ? legacyVoucher.status() : voucher.status;
            java.time.LocalDate voucherDate = scope == null ? legacyVoucher.voucherDate() : voucher.voucherDate;
            if (scope == null && !tenantCode.equals(legacyVoucher.tenantCode()))
                throw badRequest(4755, "不能关联其他企业的凭证");
            if (voucherYear != transaction.year() || voucherMonth != transaction.month())
                throw badRequest(4756, "资金流水与凭证必须属于同一会计期间");
            if (totalDebit.compareTo(totalCredit) != 0)
                throw badRequest(4757, "借贷不平衡的凭证不能关联");
            if (totalDebit.compareTo(transaction.amount()) != 0)
                throw badRequest(4758, "凭证金额与资金流水金额不一致");
            if ((scope == null ? linkService.findByVoucherId(voucherId)
                : linkService.findByVoucherId(scope, voucherId)).isPresent())
                throw badRequest(4759, "该凭证已关联其他业务，不能重复作为会计来源");
            var audit = beginPostingAudit(scope, VOUCHER_LINK_AUDIT_ACTION, transaction);
            BusinessVoucherLink createdLink = scope == null
                ? linkService.create(tenantCode, businessType(transaction), transaction.transactionId(), ACTION, voucherId)
                : linkService.create(scope, businessType(transaction), transaction.transactionId(), ACTION, voucherId);
            FundTransaction linked = withVoucher(transaction, internalNo, "已关联已有凭证");
            saveTransaction(scope, linked);
            if (scope == null) {
                if (auditService != null) auditService.record(tenantCode, "资金流水关联已有凭证", "资金流水",
                    transactionNo, "未制证", internalNo + "；依据：" + confirmationBasis);
            } else {
                FundTransaction written = requireWrittenTransaction(scope, linked);
                BusinessVoucherLink writtenLink = requireWrittenLink(scope, written, createdLink);
                verifyWrittenVoucher(scope, writtenLink, voucherStatus, internalNo);
                audit.appendFundVoucherLinkChange(new VoucherLinkAuditProof(scope, transaction, written,
                    writtenLink, voucherStatus, confirmationBasis, true));
            }
            return new FundVoucherPostingStatus(transactionNo, "已关联已有凭证", voucherId, internalNo,
                voucherStatus, voucherDate);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FundVoucherPostingStatus unlinkExisting(String transactionNo, String tenantCode, String reason) {
        try (FundBusinessScope scope = writableScope(tenantCode, FundBusinessAction.VOUCHER_UNLINK)) {
            guard(tenantCode);
            FundTransaction transaction = requireTransaction(scope, tenantCode, transactionNo, false);
            if (!"已关联已有凭证".equals(transaction.status())) {
                throw badRequest(4760, "只有关联已有凭证的资金流水允许解除关联；系统生成的凭证请走作废或冲销流程");
            }
            BusinessVoucherLink link = (scope == null
                ? linkService.find(tenantCode, businessType(transaction), transaction.transactionId(), ACTION)
                : linkService.find(scope, businessType(transaction), transaction.transactionId(), ACTION))
                .orElseThrow(() -> badRequest(4761, "资金流水的凭证关联记录不存在"));
            VoucherResponse legacyVoucher = scope == null ? voucherService.detail(link.voucherId()) : null;
            VoucherCoreRow.BusinessReference voucher = scope == null ? null
                : voucherService.findFundBusinessVoucherStatus(scope, link.voucherId());
            String internalNo = scope == null ? legacyVoucher.internalNo() : voucher.internalNo;
            var audit = beginPostingAudit(scope, VOUCHER_UNLINK_AUDIT_ACTION, transaction);
            if (scope == null) linkService.delete(link);
            else linkService.delete(scope, link);
            FundTransaction unlinked = withVoucher(transaction, "", "未制证");
            saveTransaction(scope, unlinked);
            if (scope == null) {
                if (auditService != null) auditService.record(tenantCode, "资金流水解除已有凭证关联", "资金流水",
                    transactionNo, internalNo, "未制证；原因：" + value(reason));
            } else {
                FundTransaction written = requireWrittenTransaction(scope, unlinked);
                if (linkService.find(scope, businessType(written), written.transactionId(), ACTION).isPresent()) {
                    throw invalidPostingReadback();
                }
                verifyWrittenVoucher(scope, link, voucher.status, internalNo);
                audit.appendFundVoucherLinkChange(new VoucherLinkAuditProof(scope, transaction, written,
                    link, voucher.status, reason, false));
            }
            return new FundVoucherPostingStatus(transactionNo, "未生成凭证", 0, "", "", transaction.transactionDate());
        }
    }

    private List<String> matchReasons(FundTransaction transaction, VoucherResponse voucher) {
        return matchReasons(transaction, voucher.voucherDate(), voucher.summary());
    }

    private List<String> matchReasons(FundTransaction transaction, VoucherCoreRow.BusinessReference voucher) {
        return matchReasons(transaction, voucher.voucherDate, voucher.summary);
    }

    private List<String> matchReasons(FundTransaction transaction, java.time.LocalDate voucherDate, String summary) {
        java.util.ArrayList<String> reasons = new java.util.ArrayList<>();
        reasons.add("金额相同");
        if (voucherDate.equals(transaction.transactionDate())) reasons.add("日期一致");
        else reasons.add("日期相差" + Math.abs(ChronoUnit.DAYS.between(voucherDate, transaction.transactionDate())) + "天");
        if (!value(transaction.summary()).isBlank() && value(summary).contains(value(transaction.summary()))) reasons.add("摘要相似");
        return List.copyOf(reasons);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FundVoucherPostingStatus synchronize(String transactionNo, FundVoucherSyncRequest request) {
        try (FundBusinessScope scope = writableScope(request.tenantCode(), FundBusinessAction.VOUCHER_SYNC)) {
            guard(request.tenantCode(), true);
            FundTransaction transaction = requireTransaction(scope, request.tenantCode(), transactionNo, true);
            BusinessVoucherLink link = (scope == null
                ? linkService.find(request.tenantCode(), businessType(transaction), transaction.transactionId(), ACTION)
                : linkService.find(scope, businessType(transaction), transaction.transactionId(), ACTION))
                .orElseThrow(() -> badRequest(4746, "该资金流水尚未生成凭证"));
            VoucherResponse legacyVoucher = scope == null ? voucherService.detail(link.voucherId()) : null;
            VoucherCoreRow.BusinessReference voucher = scope == null ? null
                : voucherService.findFundBusinessVoucherStatus(scope, link.voucherId());
            long linkedVoucherId = scope == null ? legacyVoucher.voucherId() : voucher.voucherId;
            String voucherStatus = scope == null ? legacyVoucher.status() : voucher.status;
            String internalNo = scope == null ? legacyVoucher.internalNo() : voucher.internalNo;
            if ("已记账".equals(voucherStatus)) {
                throw badRequest(4747, "关联凭证已记账，请先在凭证管理中按反记账或冲销流程处理");
            }
            boolean mustReturnToDraft = "已审核".equals(voucherStatus) || "待复核".equals(voucherStatus);
            if (mustReturnToDraft) {
                if (permissionService != null) permissionService.require("voucher:review");
            } else if (!"草稿".equals(voucherStatus)) {
                throw badRequest(4748, "当前关联凭证状态不允许同步更新：" + voucherStatus);
            }
            if (link.manualModified() && !request.confirmOverwrite()) {
                throw badRequest(4749, "资金流水或关联草稿已发生变更，请确认差异后再覆盖");
            }
            String counterpart = value(request.counterpartSubjectCode());
            if (counterpart.isBlank() && !"内部转账".equals(transaction.businessType())) {
                counterpart = (scope == null ? templateService.snapshot(legacyVoucher.voucherId())
                    : templateService.snapshot(scope, voucher.voucherId)).subjectMapping()
                    .getOrDefault("对方科目", "");
            }
            FundVoucherPreview preview = previewTransaction(scope, transaction,
                new FundVoucherPostingRequest(request.tenantCode(), counterpart));
            var audit = beginPostingAudit(scope, VOUCHER_SYNC_AUDIT_ACTION, transaction);
            if (mustReturnToDraft) voucherService.returnToDraft(linkedVoucherId);
            VoucherResponse updatedVoucher = voucherService.updateFromBusiness(linkedVoucherId, toVoucherRequest(transaction, preview));
            BusinessVoucherLink synchronizedLink = scope == null ? linkService.synchronize(link)
                : linkService.synchronize(scope, link);
            FundVoucherPostingStatus result = status(scope, transactionNo, request.tenantCode());
            if (scope == null) {
                if (auditService != null) auditService.record(request.tenantCode(), "同步资金流水关联凭证", "资金流水",
                    transactionNo, link.differenceStatus(), internalNo);
            } else {
                BusinessVoucherLink writtenLink = requireWrittenLink(scope, transaction, synchronizedLink);
                if (result.voucherId() != updatedVoucher.voucherId() || result.voucherId() != writtenLink.voucherId()
                    || !Objects.equals(result.voucherStatus(), updatedVoucher.status())
                    || !Objects.equals(result.voucherNo(), updatedVoucher.internalNo())) {
                    throw invalidPostingReadback();
                }
                audit.appendFundVoucherLinkChange(new VoucherLinkAuditProof(scope, transaction, link, writtenLink,
                    voucherStatus, result.voucherStatus()));
            }
            return result;
        }
    }

    private TenantBusinessAuditWriter.Context beginPostingAudit(FundBusinessScope scope, String action,
        FundTransaction transaction) {
        if (scope == null) return null;
        if (moduleAudit == null) throw new IllegalStateException("资金企业审计服务未装配");
        return moduleAudit.beginFund(scope, action, FUND_TRANSACTION_AUDIT_TARGET, Long.toString(transaction.transactionId()));
    }

    private FundTransaction requireWrittenTransaction(FundBusinessScope scope, FundTransaction expected) {
        FundTransaction written = requireTransaction(scope, expected.tenantCode(), expected.transactionNo(), false);
        if (written.transactionId() != expected.transactionId() || written.year() != expected.year()
            || written.month() != expected.month() || !Objects.equals(written.status(), expected.status())
            || !Objects.equals(written.voucherNo(), expected.voucherNo())) throw invalidPostingReadback();
        return written;
    }

    private BusinessVoucherLink requireWrittenLink(FundBusinessScope scope, FundTransaction transaction, BusinessVoucherLink expected) {
        var written = linkService.find(scope, businessType(transaction), transaction.transactionId(), ACTION)
            .orElseThrow(FundVoucherPostingService::invalidPostingReadback);
        if (!expected.equals(written)) throw invalidPostingReadback();
        return written;
    }

    private void verifyWrittenVoucher(FundBusinessScope scope, BusinessVoucherLink link, String status, String internalNo) {
        var written = voucherService.findFundBusinessVoucherStatus(scope, link.voucherId());
        if (!Objects.equals(written.voucherId, link.voucherId()) || !Objects.equals(written.status, status)
            || !Objects.equals(written.internalNo, internalNo)) throw invalidPostingReadback();
    }

    private static TenantLifecycleFenceException invalidPostingReadback() {
        return new TenantLifecycleFenceException("资金制证、关联或同步结果与实际读回不一致");
    }

    /** 由用户制证事务内已创建凭证与读回的资金流水、关联签发的一次性审计来源。 */
    public static final class VoucherCreatedAuditProof {
        private final FundBusinessScope sourceScope;
        private final Thread owner = Thread.currentThread();
        private final String targetCode;
        private final AuditEventIdentity sourceIdentity;
        private boolean claimed;

        private VoucherCreatedAuditProof(FundBusinessScope scope, FundTransaction before, FundTransaction written,
            BusinessVoucherLink link, VoucherResponse voucher) {
            String tenantCode = scope.getTenantCode();
            String transactionNo = written.transactionNo();
            String businessNo = voucher.businessNo();
            if (!tenantCode.equals(before.tenantCode()) || !tenantCode.equals(written.tenantCode())
                || !tenantCode.equals(link.tenantCode()) || !tenantCode.equals(voucher.tenantCode())
                || transactionNo == null || transactionNo.isBlank() || !transactionNo.equals(before.transactionNo())
                || !MODULE.equals(voucher.source()) || !transactionNo.trim().equals(voucher.sourceNo())
                || link.businessId() != written.transactionId() || link.voucherId() != voucher.voucherId()
                || businessNo == null || businessNo.isBlank()) {
                throw invalidPostingReadback();
            }
            this.sourceScope = scope;
            this.targetCode = Long.toString(written.transactionId());
            this.sourceIdentity = new AuditEventIdentity("fund.voucher-created.v1", businessNo, null);
        }

        public FundBusinessScope sourceScope() { return sourceScope; }

        public boolean matches(String actionType, String targetType, String targetCode) {
            return VOUCHER_CREATED_AUDIT_ACTION.equals(actionType) && FUND_TRANSACTION_AUDIT_TARGET.equals(targetType)
                && this.targetCode.equals(targetCode);
        }

        public AuditEventIdentity claimAuditSource() {
            if (Thread.currentThread() != owner || claimed) throw invalidPostingReadback();
            sourceScope.checkCurrentAction();
            claimed = true;
            return sourceIdentity;
        }
    }

    /** 只由已核对的固定表关联新增、解除或同步签发。 */
    public static final class VoucherLinkAuditProof {
        private final FundBusinessScope sourceScope;
        private final FundBusinessAction requiredAction;
        private final String targetCode, beforeSnapshot, afterSnapshot;
        private final AuditEventIdentity sourceIdentity;
        private boolean claimed;

        private VoucherLinkAuditProof(FundBusinessScope scope, FundTransaction before, FundTransaction written,
            BusinessVoucherLink link, String voucherStatus, String explanation, boolean linked) {
            requireLinkAuditTarget(scope, written, link);
            if (!written.tenantCode().equals(before.tenantCode()) || before.transactionId() != written.transactionId()) {
                throw invalidPostingReadback();
            }
            sourceScope = scope;
            requiredAction = linked ? FundBusinessAction.VOUCHER_LINK : FundBusinessAction.VOUCHER_UNLINK;
            targetCode = Long.toString(written.transactionId());
            beforeSnapshot = postingAuditSnapshot(before, linked ? null : link, linked ? null : voucherStatus);
            afterSnapshot = postingAuditFacts(written, linked ? link : null, linked ? voucherStatus : null)
                .put(linked ? "confirmationBasis" : "reason", explanation).toString();
            sourceIdentity = new AuditEventIdentity(linked ? "fund.voucher-linked.v1" : "fund.voucher-unlinked.v1",
                Long.toString(link.linkId()), null);
        }

        private VoucherLinkAuditProof(FundBusinessScope scope, FundTransaction transaction, BusinessVoucherLink before,
            BusinessVoucherLink written, String previousVoucherStatus, String writtenVoucherStatus) {
            requireLinkAuditTarget(scope, transaction, before);
            requireLinkAuditTarget(scope, transaction, written);
            if (!written.hasSynchronizedRevisionFrom(before)) throw invalidPostingReadback();
            sourceScope = scope;
            requiredAction = FundBusinessAction.VOUCHER_SYNC;
            targetCode = Long.toString(transaction.transactionId());
            beforeSnapshot = postingAuditSnapshot(transaction, before, previousVoucherStatus);
            afterSnapshot = postingAuditSnapshot(transaction, written, writtenVoucherStatus);
            sourceIdentity = new AuditEventIdentity("fund.voucher-link-synchronized.v1",
                written.linkId() + ":" + written.businessRevision(), null);
        }

        private static void requireLinkAuditTarget(FundBusinessScope scope, FundTransaction transaction,
            BusinessVoucherLink link) {
            scope.checkCurrentAction();
            String tenantCode = scope.getTenantCode();
            if (!tenantCode.equals(transaction.tenantCode()) || !tenantCode.equals(link.tenantCode())
                || link.linkId() <= 0 || link.voucherId() <= 0 || transaction.transactionId() != link.businessId()
                || !ACTION.equals(link.businessAction())) throw invalidPostingReadback();
        }

        public FundBusinessScope sourceScope() { return sourceScope; }
        public FundBusinessAction requiredAction() { return requiredAction; }
        public String beforeSnapshot() { return beforeSnapshot; }
        public String afterSnapshot() { return afterSnapshot; }

        public boolean matches(String actionType, String targetType, String targetCode) {
            String expectedAction = switch (requiredAction) {
                case VOUCHER_LINK -> VOUCHER_LINK_AUDIT_ACTION;
                case VOUCHER_UNLINK -> VOUCHER_UNLINK_AUDIT_ACTION;
                case VOUCHER_SYNC -> VOUCHER_SYNC_AUDIT_ACTION;
                default -> throw invalidPostingReadback();
            };
            return expectedAction.equals(actionType)
                && FUND_TRANSACTION_AUDIT_TARGET.equals(targetType) && this.targetCode.equals(targetCode);
        }

        public AuditEventIdentity claimAuditSource() {
            sourceScope.checkCurrentAction();
            if (claimed) throw invalidPostingReadback();
            claimed = true;
            return sourceIdentity;
        }
    }

    private static String postingAuditSnapshot(FundTransaction transaction, BusinessVoucherLink link, String voucherStatus) {
        return postingAuditFacts(transaction, link, voucherStatus).toString();
    }

    private static com.fasterxml.jackson.databind.node.ObjectNode postingAuditFacts(FundTransaction transaction,
        BusinessVoucherLink link, String voucherStatus) {
        var snapshot = AUDIT_JSON.createObjectNode().put("transactionId", Long.toString(transaction.transactionId()))
            .put("transactionNo", transaction.transactionNo()).put("year", transaction.year()).put("month", transaction.month())
            .put("status", transaction.status()).put("voucherNo", transaction.voucherNo());
        if (link != null) {
            snapshot.put("linkId", Long.toString(link.linkId())).put("voucherId", Long.toString(link.voucherId()))
                .put("voucherStatus", voucherStatus).put("linkStatus", link.linkStatus()).put("differenceStatus", link.differenceStatus())
                .put("businessRevision", Long.toString(link.businessRevision())).put("voucherRevision", Long.toString(link.voucherRevision()));
        }
        return snapshot;
    }

    private List<FundVoucherPreviewEntry> receiptEntries(
        FundBusinessScope scope,
        FundTransaction transaction,
        FundVoucherPostingRequest request,
        BusinessVoucherTemplate template
    ) {
        AccountingSubjectResponse accountSubject = requireSubject(scope, transaction.tenantCode(), transaction.year(), account(scope, transaction).subjectCode());
        AccountingSubjectResponse counterpart = requireSubject(scope, transaction.tenantCode(), transaction.year(),
            counterpartSubjectCode(request, template));
        return List.of(
            entry(accountSubject, transaction.summary(), transaction.amount(), BigDecimal.ZERO),
            entry(counterpart, transaction.summary(), BigDecimal.ZERO, transaction.amount())
        );
    }

    private List<FundVoucherPreviewEntry> paymentEntries(
        FundBusinessScope scope,
        FundTransaction transaction,
        FundVoucherPostingRequest request,
        BusinessVoucherTemplate template
    ) {
        AccountingSubjectResponse accountSubject = requireSubject(scope, transaction.tenantCode(), transaction.year(), account(scope, transaction).subjectCode());
        AccountingSubjectResponse counterpart = requireSubject(scope, transaction.tenantCode(), transaction.year(),
            counterpartSubjectCode(request, template));
        return List.of(
            entry(counterpart, transaction.summary(), transaction.amount(), BigDecimal.ZERO),
            entry(accountSubject, transaction.summary(), BigDecimal.ZERO, transaction.amount())
        );
    }

    private List<FundVoucherPreviewEntry> transferEntries(FundBusinessScope scope, FundTransaction transaction) {
        FundAccount from = requireAccount(scope, transaction.tenantCode(), transaction.fromAccountCode());
        FundAccount to = requireAccount(scope, transaction.tenantCode(), transaction.toAccountCode());
        AccountingSubjectResponse toSubject = requireSubject(scope, transaction.tenantCode(), transaction.year(), to.subjectCode());
        AccountingSubjectResponse fromSubject = requireSubject(scope, transaction.tenantCode(), transaction.year(), from.subjectCode());
        return List.of(
            entry(toSubject, transaction.summary(), transaction.amount(), BigDecimal.ZERO),
            entry(fromSubject, transaction.summary(), BigDecimal.ZERO, transaction.amount())
        );
    }

    private VoucherCreateRequest toVoucherRequest(FundTransaction transaction, FundVoucherPreview preview) {
        List<VoucherEntryRequest> entries = preview.entries().stream()
            .map(entry -> new VoucherEntryRequest(entry.subjectCode(), entry.summary(), entry.debitAmount(), entry.creditAmount(), entry.auxiliaries(), null))
            .toList();
        return new VoucherCreateRequest(transaction.tenantCode(), transaction.year(), transaction.month(), null,
            preview.voucherType(), preview.voucherDate(), preview.summary(), MODULE, transaction.transactionNo(), entries);
    }

    private FundVoucherPreviewEntry entry(
        AccountingSubjectResponse subject,
        String summary,
        BigDecimal debitAmount,
        BigDecimal creditAmount
    ) {
        return new FundVoucherPreviewEntry(subject.subjectCode(), subject.subjectName(), summary, debitAmount, creditAmount, List.of());
    }

    private String counterpartSubjectCode(FundVoucherPostingRequest request, BusinessVoucherTemplate template) {
        String manual = value(request.counterpartSubjectCode());
        if (!manual.isBlank()) return manual;
        if (template != null) {
            String mapped = template.subjectMapping().getOrDefault("对方科目", "");
            if (!mapped.isBlank()) return mapped;
        }
        throw badRequest(4743, "请选择对方末级科目，或先配置资金凭证模板");
    }

    private FundAccount account(FundBusinessScope scope, FundTransaction transaction) {
        return requireAccount(scope, transaction.tenantCode(), transaction.accountCode());
    }

    private FundTransaction requireTransaction(FundBusinessScope scope, String tenantCode, String transactionNo,
        boolean withDimensions) {
        if (scope != null && !tenantCode.equals(scope.getTenantCode())) {
            throw new BusinessException(4404, "不能访问其他企业的资金流水", HttpStatus.FORBIDDEN);
        }
        return (scope == null ? repository.findTransaction(tenantCode, transactionNo)
            : withDimensions
                ? fundService.findTransactionWithDimensions(scope, tenantCode, transactionNo)
                : fundService.findTransaction(scope, tenantCode, transactionNo))
            .orElseThrow(() -> new BusinessException(4733, "资金流水不存在", HttpStatus.NOT_FOUND));
    }

    private FundAccount requireAccount(FundBusinessScope scope, String tenantCode, String accountCode) {
        if (scope != null && !tenantCode.equals(scope.getTenantCode())) {
            throw new BusinessException(4404, "不能访问其他企业的资金账户", HttpStatus.FORBIDDEN);
        }
        return (scope == null ? repository.findAccount(tenantCode, accountCode)
            : fundService.findAccount(tenantCode, accountCode, scope))
            .orElseThrow(() -> new BusinessException(4710, "资金账户不存在", HttpStatus.NOT_FOUND));
    }

    private AccountingSubjectResponse requireSubject(FundBusinessScope scope, String tenantCode, int year, String subjectCode) {
        if (scope != null && !tenantCode.equals(scope.getTenantCode())) {
            throw new BusinessException(4404, "不能访问其他企业的科目", HttpStatus.FORBIDDEN);
        }
        AccountingSubjectResponse subject = scope == null
            ? subjectService.find(tenantCode, year, subjectCode)
            : subjectService.findForFundBusiness(scope, year, subjectCode);
        if (!subject.enabled() || !subject.leaf()) {
            throw badRequest(4744, "请选择已启用末级科目：" + subjectCode);
        }
        return subject;
    }

    private FundTransaction withVoucher(FundTransaction transaction, String voucherNo) {
        return withVoucher(transaction, voucherNo, "已生成凭证");
    }

    private FundTransaction withVoucher(FundTransaction transaction, String voucherNo, String status) {
        return new FundTransaction(
            transaction.transactionId(), transaction.tenantCode(), transaction.transactionNo(), transaction.year(), transaction.month(),
            transaction.transactionDate(), transaction.businessType(), transaction.accountCode(), transaction.accountName(),
            transaction.fromAccountCode(), transaction.fromAccountName(), transaction.toAccountCode(), transaction.toAccountName(),
            transaction.settlementMethodCode(), transaction.settlementMethodName(), transaction.amount(), transaction.settlementNo(),
            transaction.summary(), transaction.counterparty(), transaction.supplierValueCode(), transaction.remark(), voucherNo,
            status, transaction.createdAt(), java.time.LocalDateTime.now()
        );
    }

    private Map<String, String> businessData(FundTransaction transaction) {
        Map<String, String> data = new LinkedHashMap<>();
        data.put("业务类型", transaction.businessType());
        data.put("结算方式", transaction.settlementMethodName());
        data.put("资金账户", transaction.accountCode());
        data.put("转出账户", transaction.fromAccountCode());
        data.put("转入账户", transaction.toAccountCode());
        data.put("金额", transaction.amount().toPlainString());
        data.put("对方", transaction.counterparty());
        return Map.copyOf(data);
    }

    private String businessType(FundTransaction transaction) {
        return MODULE + "-" + transaction.businessType();
    }

    private boolean generated(FundTransaction transaction) {
        return !value(transaction.voucherNo()).isBlank();
    }

    private void saveTransaction(FundBusinessScope scope, FundTransaction transaction) {
        if (scope == null) repository.saveTransaction(transaction);
        else fundService.saveTransaction(scope, transaction);
    }

    private FundBusinessScope readScope(String tenantCode, FundBusinessAction action) {
        if (tableRoutes == null) return null;
        FundBusinessScope scope = tableRoutes.currentFundBusiness(tenantCode, action);
        if (!tenantCode.equals(scope.getTenantCode())) {
            scope.close();
            throw new BusinessException(4404, "不能访问其他企业的资金流水", HttpStatus.FORBIDDEN);
        }
        return scope;
    }

    private FundBusinessScope writableScope(String tenantCode, FundBusinessAction action) {
        if (tableRoutes == null) return null;
        FundBusinessScope scope = tableRoutes.currentFundBusiness(tableRoutes.currentExclusiveWrite(), action);
        if (!tenantCode.equals(scope.getTenantCode())) {
            scope.close();
            throw new BusinessException(4404, "不能访问其他企业的资金流水", HttpStatus.FORBIDDEN);
        }
        return scope;
    }

    private void ensurePeriod(FundBusinessScope scope, String tenantCode, int year, int month, String action) {
        if (scope == null) periodService.ensureAccountingMutationAllowed(tenantCode, year, month, action);
        else periodService.ensureAccountingMutationAllowed(scope, year, month, action);
    }

    private String value(String value) {
        return value == null ? "" : value.trim();
    }

    private BusinessException badRequest(int code, String message) {
        return new BusinessException(code, message, HttpStatus.BAD_REQUEST);
    }

    private void guard(String tenantCode) {
        guard(tenantCode, false);
    }

    /** 同步可能退回凭证并发布通知，外层首次取排他，避免共享升级。 */
    private void guard(String tenantCode, boolean publishesNotice) {
        if (lifecycleWriteGuard != null) {
            if (publishesNotice) lifecycleWriteGuard.lockForExclusiveEnabledTenant(tenantCode);
            else lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }
}
