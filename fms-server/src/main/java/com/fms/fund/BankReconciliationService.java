package com.fms.fund;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.AuditService;
import com.fms.audit.TenantAssetFundBusinessAudit;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.common.exception.BusinessException;
import com.fms.period.AccountingPeriodService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.PlatformCreationArchivePrefetcher;
import com.fms.tenant.PlatformCreationArchivePrefetcher.ArchiveSnapshotChanged;
import com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive;
import com.fms.tenant.TenantTableRouteService.FundBusinessAction;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.voucher.VoucherService;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class BankReconciliationService {
    private static final ObjectMapper AUDIT_JSON = new ObjectMapper();
    private final FundRepository fundRepository;
    private final BankReconciliationRepository reconciliationRepository;
    private final VoucherService voucherService;
    private final AccountingPeriodService periodService;
    private final AuditService auditService;
    private final FundService fundService;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final TenantTableRouteService tableRoutes;
    private final EnterpriseBankReconciliationMapper reconciliationMapper;
    private TenantAssetFundBusinessAudit moduleAudit;
    private TransactionTemplate bankTransaction;
    private PlatformCreationArchivePrefetcher archivePrefetcher;

    public BankReconciliationService(
        FundRepository fundRepository,
        BankReconciliationRepository reconciliationRepository,
        VoucherService voucherService,
        AccountingPeriodService periodService
    ) {
        this(fundRepository, reconciliationRepository, voucherService, periodService, null, null, null, null, null);
    }

    BankReconciliationService(FundRepository fundRepository,
        BankReconciliationRepository reconciliationRepository, VoucherService voucherService,
        AccountingPeriodService periodService, FundService fundService) {
        this(fundRepository, reconciliationRepository, voucherService, periodService, null, fundService, null, null, null);
    }

    public BankReconciliationService(
        FundRepository fundRepository,
        BankReconciliationRepository reconciliationRepository,
        VoucherService voucherService,
        AccountingPeriodService periodService,
        AuditService auditService,
        FundService fundService
    ) {
        this(fundRepository, reconciliationRepository, voucherService, periodService, auditService, fundService, null, null, null);
    }

    public BankReconciliationService(
        FundRepository fundRepository,
        BankReconciliationRepository reconciliationRepository,
        VoucherService voucherService,
        AccountingPeriodService periodService,
        AuditService auditService,
        FundService fundService,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this.fundRepository = fundRepository;
        this.reconciliationRepository = reconciliationRepository;
        this.voucherService = voucherService;
        this.periodService = periodService;
        this.auditService = auditService;
        this.fundService = fundService;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.tableRoutes = null;
        this.reconciliationMapper = null;
    }

    @Autowired
    public BankReconciliationService(
        FundRepository fundRepository,
        BankReconciliationRepository reconciliationRepository,
        VoucherService voucherService,
        AccountingPeriodService periodService,
        AuditService auditService,
        FundService fundService,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService tableRoutes,
        EnterpriseBankReconciliationMapper reconciliationMapper
    ) {
        this.fundRepository = fundRepository;
        this.reconciliationRepository = reconciliationRepository;
        this.voucherService = voucherService;
        this.periodService = periodService;
        this.auditService = auditService;
        this.fundService = fundService;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.tableRoutes = tableRoutes;
        this.reconciliationMapper = reconciliationMapper;
    }

    @Autowired
    public void setModuleAudit(TenantAssetFundBusinessAudit moduleAudit) {
        this.moduleAudit = moduleAudit;
    }

    @Autowired
    void setArchiveTransactions(PlatformTransactionManager transactionManager, PlatformCreationArchivePrefetcher prefetcher) {
        bankTransaction = new TransactionTemplate(transactionManager);
        bankTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        archivePrefetcher = Objects.requireNonNull(prefetcher);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BankReconciliationResult importStatement(BankStatementImportRequest request) {
        try (FundBusinessScope scope = writableScope(request.tenantCode(), FundBusinessAction.RECONCILIATION_IMPORT)) {
            guardTenant(request.tenantCode());
            ensurePeriod(scope, request.tenantCode(), request.year(), request.month(), "导入银行对账单");
            FundAccount account = requireBankAccount(request.tenantCode(), request.accountCode(), scope);
            if (request.lines() == null || request.lines().isEmpty()) {
                throw badRequest(4751, "请导入银行对账单明细");
            }
            List<BankStatementLine> lines = request.lines().stream()
                .map(line -> validateLine(line, scope == null ? reconciliationRepository.nextStatementLineId() : 0))
                .toList();
            BankReconciliation reconciliation = new BankReconciliation(
                scope == null ? reconciliationRepository.nextReconciliationId() : 0, request.tenantCode(),
                request.year(), request.month(), account.accountCode(), autoMatch(scope, request, lines), false, null
            );
            if (scope == null) {
                var saved = reconciliationRepository.save(reconciliation);
                audit("导入银行对账单", request.tenantCode(), "银行对账", Long.toString(saved.reconciliationId()), "-", saved);
                return result(saved, null);
            }
            requireModuleAudit();
            var pending = FundService.reserveFundAuditAtCommit();
            Instant occurredAt = Instant.now();
            var saved = mapper().insert(scope, reconciliation);
            var written = requireReconciliationReadback(scope, saved, false);
            var result = result(written, scope);
            var audit = beginBankAudit(scope, "导入银行对账单", written.reconciliationId());
            var proof = new BankAuditProof(scope, BankAuditAction.IMPORT, written.reconciliationId(), null,
                "{}", reconciliationAuditSnapshot(written), occurredAt);
            pending.prepare(() -> audit.appendBankReconciliation(proof));
            return result;
        }
    }

    public BankReconciliationResult manualMatch(BankManualMatchRequest request) {
        return runBankArchive(mode -> manualMatch(request, mode));
    }

    private BankReconciliationResult manualMatch(BankManualMatchRequest request, BankArchiveRun mode) {
        try (FundBusinessScope scope = writableScope(request.tenantCode(), FundBusinessAction.RECONCILIATION_MATCH)) {
            guardTenant(request.tenantCode());
            var matched = manualMatch(scope, request, mode);
            if (mode != null && mode.planning) return null;
            var result = result(matched.written(), scope);
            appendMatchAudit(matched, mode);
            return result;
        }
    }

    public BankStatementRouteResult routeBankLine(BankStatementRouteRequest request) {
        return runBankArchive(mode -> routeBankLine(request, mode));
    }

    private synchronized BankStatementRouteResult routeBankLine(BankStatementRouteRequest request, BankArchiveRun mode) {
        try (FundBusinessScope scope = writableScope(request.tenantCode(), FundBusinessAction.ROUTE_TRANSACTION)) {
            guardTenant(request.tenantCode());
            if (fundService == null) throw new IllegalStateException("资金流水服务不可用");
            BankReconciliation reconciliation = requireReconciliation(scope, request.tenantCode(), request.reconciliationId(), false);
            ensurePeriod(scope, reconciliation.tenantCode(), reconciliation.year(), reconciliation.month(),
                "银行流水生成企业资金流水");
            if (reconciliation.completed()) throw badRequest(4762, "对账已完成，不能再处理银行未达流水");
            BankStatementLine line = statementLines(reconciliation).stream()
                .filter(item -> item.statementLineId() == request.statementLineId())
                .findFirst().orElseThrow(() -> new BusinessException(4753, "银行流水不存在", HttpStatus.NOT_FOUND));
            if (!isBlank(line.matchedTransactionNo())) throw badRequest(4754, "银行流水已匹配");
            if (prepareBankArchive(mode, scope, reconciliation.reconciliationId(), line.statementLineId(),
                BankAuditAction.MATCH, BankAuditAction.ROUTE)) return null;
            String businessType = line.incomeAmount().compareTo(BigDecimal.ZERO) > 0 ? "收款" : "付款";
            var audit = beginBankAudit(scope, "银行流水生成企业资金流水", line.statementLineId());
            Instant occurredAt = Instant.now();
            FundTransactionResponse transaction = fundService.createTransaction(scope, new FundTransactionRequest(
                request.tenantCode(), reconciliation.year(), reconciliation.month(), line.transactionDate(), businessType,
                reconciliation.accountCode(), "", "", request.settlementMethodCode(), amount(line), line.bankSerialNo(),
                line.summary(), text(request.counterparty()), "",
                "银行对账单流水 " + line.statementLineId() + " 转为企业流水；" + text(request.remark())
            ));
            var matched = manualMatch(scope, new BankManualMatchRequest(request.tenantCode(),
                reconciliation.reconciliationId(), transaction.transactionNo(), line.statementLineId()), null);
            var result = result(matched.written(), scope);
            var proof = audit == null ? null : new BankAuditProof(scope, BankAuditAction.ROUTE,
                matched.written().reconciliationId(), matched.lineAfter().statementLineId(),
                statementMatchAuditSnapshot(reconciliation.reconciliationId(), line),
                statementMatchAuditSnapshot(reconciliation.reconciliationId(), matched.lineAfter()), occurredAt);
            appendMatchAudit(matched, mode);
            if (audit == null) {
                audit("银行流水生成企业资金流水", request.tenantCode(), "银行对账", Long.toString(line.statementLineId()), line, transaction);
            } else {
                audit.appendBankReconciliation(proof, archiveFor(mode, proof));
            }
            return new BankStatementRouteResult(transaction, result);
        }
    }

    public BankBalanceAdjustment complete(BankReconciliationCompleteRequest request) {
        return runBankArchive(mode -> complete(request, mode));
    }

    private BankBalanceAdjustment complete(BankReconciliationCompleteRequest request, BankArchiveRun mode) {
        try (FundBusinessScope scope = writableScope(request.tenantCode(), FundBusinessAction.RECONCILIATION_COMPLETE)) {
            guardTenant(request.tenantCode());
            BankReconciliation reconciliation = requireReconciliation(scope, request.tenantCode(), request.reconciliationId(), true);
            ensurePeriod(scope, reconciliation.tenantCode(), reconciliation.year(), reconciliation.month(), "完成银行对账");
            if (scope != null && reconciliation.completed()) {
                if (reconciliation.adjustment() == null) throw invalidReadback();
                return reconciliation.adjustment();
            }
            BankBalanceAdjustment adjustment = adjustment(reconciliation, scope);
            if (prepareBankArchive(mode, scope, reconciliation.reconciliationId(), null, BankAuditAction.COMPLETE)) return null;
            if (scope == null) {
                reconciliationRepository.save(reconciliation.completed(adjustment));
                audit("完成银行对账", request.tenantCode(), "银行对账", Long.toString(reconciliation.reconciliationId()),
                    reconciliation, adjustment);
                return adjustment;
            }
            var audit = beginBankAudit(scope, "完成银行对账", reconciliation.reconciliationId());
            Instant occurredAt = Instant.now();
            mapper().complete(scope, reconciliation.reconciliationId(), adjustment);
            var expected = reconciliation.completed(adjustment);
            var written = requireReconciliationReadback(scope, expected, true);
            var proof = new BankAuditProof(scope, BankAuditAction.COMPLETE,
                written.reconciliationId(), null, reconciliationAuditSnapshot(reconciliation),
                reconciliationAuditSnapshot(written), occurredAt);
            audit.appendBankReconciliation(proof, archiveFor(mode, proof));
            return written.adjustment();
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BankReconciliationResult detail(String tenantCode, long reconciliationId) {
        try (FundBusinessScope scope = readScope(tenantCode)) {
            return result(requireReconciliation(scope, tenantCode, reconciliationId, true), scope);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<BankReconciliationResult> list(String tenantCode) {
        try (FundBusinessScope scope = readScope(tenantCode)) {
            List<BankReconciliation> reconciliations = scope == null
                ? reconciliationRepository.findByTenant(tenantCode)
                : mapper().findAll(scope, true);
            return reconciliations.stream().map(row -> result(row, scope)).toList();
        }
    }

    private List<BankStatementLine> autoMatch(FundBusinessScope scope, BankStatementImportRequest request,
        List<BankStatementLine> lines) {
        Set<String> usedTransactions = scope == null ? new HashSet<>()
            : mapper().findMatchedTransactionNumbers(scope, request.accountCode());
        List<FundTransaction> sourceTransactions = scope == null ? fundRepository.findTransactions(request.tenantCode())
            : fundService.findTransactions(scope, request.tenantCode());
        List<FundTransactionResponse> transactions = sourceTransactions.stream()
            .filter(item -> item.year() == request.year() && item.month() == request.month())
            .filter(item -> Objects.equals(item.accountCode(), request.accountCode())
                || Objects.equals(item.fromAccountCode(), request.accountCode())
                || Objects.equals(item.toAccountCode(), request.accountCode()))
            .map(item -> FundTransactionResponse.from(item, request.accountCode()))
            .toList();
        List<BankStatementLine> matchedLines = new ArrayList<>();
        for (BankStatementLine line : lines) {
            FundTransactionResponse matched = transactions.stream()
                .filter(item -> !usedTransactions.contains(item.transactionNo()))
                .filter(item -> sameDirectionAndAmount(item, line))
                .filter(item -> Math.abs(ChronoUnit.DAYS.between(item.transactionDate(), line.transactionDate())) <= 1)
                .min(Comparator.comparingLong(item -> Math.abs(ChronoUnit.DAYS.between(item.transactionDate(), line.transactionDate()))))
                .orElse(null);
            if (matched == null) {
                matchedLines.add(line);
            } else {
                usedTransactions.add(matched.transactionNo());
                matchedLines.add(line.withMatch(matched.transactionNo()));
            }
        }
        return matchedLines;
    }

    private BankMatch manualMatch(FundBusinessScope scope, BankManualMatchRequest request, BankArchiveRun mode) {
        BankReconciliation reconciliation = requireReconciliation(scope, request.tenantCode(), request.reconciliationId(), false);
        ensurePeriod(scope, reconciliation.tenantCode(), reconciliation.year(), reconciliation.month(), "手工银行对账");
        if (reconciliation.completed()) throw badRequest(4752, "对账已完成，不能继续匹配");
        FundTransaction transaction = (scope == null
            ? fundRepository.findTransaction(request.tenantCode(), request.transactionNo())
            : fundService.findTransaction(scope, request.tenantCode(), request.transactionNo()))
            .orElseThrow(() -> new BusinessException(4733, "资金流水不存在", HttpStatus.NOT_FOUND));
        List<BankStatementLine> lines = statementLines(reconciliation);
        BankStatementLine line = lines.stream()
            .filter(item -> item.statementLineId() == request.statementLineId())
            .findFirst()
            .orElseThrow(() -> new BusinessException(4753, "银行流水不存在", HttpStatus.NOT_FOUND));
        if (!isBlank(line.matchedTransactionNo())) throw badRequest(4754, "银行流水已匹配");
        Set<String> alreadyMatched = scope == null
            ? lines.stream().map(BankStatementLine::matchedTransactionNo).filter(value -> !isBlank(value))
                .collect(java.util.stream.Collectors.toSet())
            : mapper().findMatchedTransactionNumbers(scope, reconciliation.accountCode());
        if (alreadyMatched.contains(transaction.transactionNo())) throw badRequest(4755, "企业流水已匹配");
        if (!sameDirectionAndAmount(FundTransactionResponse.from(transaction, reconciliation.accountCode()), line)) {
            throw badRequest(4756, "手动匹配必须收支方向一致且金额相同");
        }
        if (prepareBankArchive(mode, scope, reconciliation.reconciliationId(), line.statementLineId(),
            BankAuditAction.MATCH)) return null;
        var pending = beginBankAudit(scope, "手工银行对账", reconciliation.reconciliationId());
        Instant occurredAt = Instant.now();
        var expectedLine = line.withMatch(transaction.transactionNo());
        List<BankStatementLine> updatedLines = lines.stream()
            .map(item -> item.statementLineId() == line.statementLineId()
                ? expectedLine : item)
            .toList();
        BankReconciliation written;
        BankStatementLine matchedLine = expectedLine;
        if (scope == null) {
            written = reconciliationRepository.save(reconciliation.withLines(updatedLines));
        } else {
            int affected = mapper().updateMatch(scope, reconciliation.reconciliationId(), line.statementLineId(),
                line.matchedTransactionNo(), transaction.transactionNo());
            if (affected != 1) throw badRequest(4754, "银行流水已匹配");
            written = requireReconciliationReadback(scope, reconciliation.withLines(updatedLines), false);
            matchedLine = written.statementLines().stream().filter(item -> item.statementLineId() == line.statementLineId())
                .findFirst().orElseThrow(BankReconciliationService::invalidReadback);
        }
        var proof = pending == null ? null : new BankAuditProof(scope, BankAuditAction.MATCH, written.reconciliationId(),
            matchedLine.statementLineId(), statementMatchAuditSnapshot(written.reconciliationId(), line),
            statementMatchAuditSnapshot(written.reconciliationId(), matchedLine), occurredAt);
        return new BankMatch(reconciliation, written, line, matchedLine, pending, proof);
    }

    private record BankMatch(BankReconciliation before, BankReconciliation written, BankStatementLine lineBefore,
        BankStatementLine lineAfter, TenantBusinessAuditWriter.Context pending, BankAuditProof proof) { }

    private void appendMatchAudit(BankMatch match, BankArchiveRun mode) {
        long reconciliationId = match.written().reconciliationId();
        if (match.pending() == null) {
            audit("手工银行对账", match.written().tenantCode(), "银行对账", Long.toString(reconciliationId),
                match.before(), match.written());
        } else {
            match.pending().appendBankReconciliation(match.proof(), archiveFor(mode, match.proof()));
        }
    }

    private enum BankAuditAction {
        IMPORT("导入银行对账单", "fund.bank-reconciliation.import.v1"),
        MATCH("手工银行对账", "fund.bank-reconciliation.match.v1"),
        ROUTE("银行流水生成企业资金流水", "fund.bank-reconciliation.route.v1"),
        COMPLETE("完成银行对账", "fund.bank-reconciliation.complete.v1");

        private final String action;
        private final String namespace;

        BankAuditAction(String action, String namespace) {
            this.action = action;
            this.namespace = namespace;
        }
    }

    private <T> T runBankArchive(Function<BankArchiveRun, T> work) {
        if (TransactionSynchronizationManager.isActualTransactionActive() || bankTransaction == null) return work.apply(null);
        if (tableRoutes == null) return bankTransaction.execute(status -> work.apply(null));
        if (archivePrefetcher == null) throw invalidReadback();
        var mode = new BankArchiveRun();
        var outcome = new java.util.concurrent.atomic.AtomicInteger(-1);
        bankTransaction.executeWithoutResult(status -> {
            trackCompletion(outcome);
            work.apply(mode);
            status.setRollbackOnly();
        });
        if (outcome.get() != TransactionSynchronization.STATUS_ROLLED_BACK) throw invalidReadback();
        mode.planning = false;
        for (int attempt = 0; attempt < 3; attempt++) {
            mode.archives.clear();
            for (var source : mode.sources.values()) {
                mode.archives.put(source.identity(), archivePrefetcher.prefetchBankReconciliation(source));
            }
            outcome.set(-1);
            try {
                T result = bankTransaction.execute(status -> {
                    trackCompletion(outcome);
                    return work.apply(mode);
                });
                if (result == null || outcome.get() != TransactionSynchronization.STATUS_COMMITTED) throw invalidReadback();
                return result;
            } catch (ArchiveSnapshotChanged changed) {
                if (outcome.get() != TransactionSynchronization.STATUS_ROLLED_BACK) throw changed;
            }
        }
        throw new TenantLifecycleFenceException("银行对账归档候选已变化，请刷新后重试");
    }

    private static void trackCompletion(java.util.concurrent.atomic.AtomicInteger outcome) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) { outcome.set(status); }
        });
    }

    private static boolean prepareBankArchive(BankArchiveRun mode, FundBusinessScope scope, long reconciliationId,
        Long lineId, BankAuditAction... actions) {
        if (mode == null) return false;
        if (scope == null) throw invalidReadback();
        for (var action : actions) {
            var identity = bankAuditIdentity(action, reconciliationId, lineId);
            if (mode.planning) {
                if (mode.sources.putIfAbsent(identity, new BankArchiveSource(scope, identity)) != null) throw invalidReadback();
            } else {
                var planned = mode.sources.get(identity);
                if (planned == null || planned.tenantId() != scope.getTenantId() || !planned.tenantCode().equals(scope.getTenantCode())) {
                    throw new TenantLifecycleFenceException("银行对账审计原来源已变化");
                }
            }
        }
        return mode.planning;
    }

    private static TenantBusinessArchive archiveFor(BankArchiveRun mode, BankAuditProof proof) {
        if (mode == null) return null;
        var archive = mode.archives.get(proof.sourceIdentity);
        if (archive == null) throw invalidReadback();
        return archive;
    }

    private static AuditEventIdentity bankAuditIdentity(BankAuditAction action, long reconciliationId, Long lineId) {
        return new AuditEventIdentity(action.namespace, Long.toString(reconciliationId),
            lineId == null ? null : Long.toString(lineId));
    }

    private static final class BankArchiveRun {
        private boolean planning = true;
        private final Map<AuditEventIdentity, BankArchiveSource> sources = new LinkedHashMap<>();
        private final Map<AuditEventIdentity, TenantBusinessArchive> archives = new LinkedHashMap<>();
    }

    /** 从已核原写权限和实际对账对象签出的本次归档读取来源。 */
    public static final class BankArchiveSource {
        private final AuditEventIdentity identity;
        private final long tenantId;
        private final String tenantCode;
        private final Thread thread = Thread.currentThread();
        private final org.springframework.security.core.context.SecurityContext security =
            org.springframework.security.core.context.SecurityContextHolder.getContext();
        private final org.springframework.security.core.Authentication authentication = security.getAuthentication();
        private final org.springframework.web.context.request.RequestAttributes request =
            org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();

        private BankArchiveSource(FundBusinessScope scope, AuditEventIdentity identity) {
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
            if (Thread.currentThread() != thread || org.springframework.security.core.context.SecurityContextHolder.getContext() != security
                || authentication == null || security.getAuthentication() != authentication || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof com.fms.security.JwtUserPrincipal principal) || principal.isCrossTenant()
                || !tenantCode.equals(principal.tenantCode()) || !tenantCode.equals(principal.homeTenantCode())
                || org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() != request
                || !(request instanceof org.springframework.web.context.request.ServletRequestAttributes servlet)
                || servlet.getRequest() == null) {
                throw new TenantLifecycleFenceException("银行对账归档来源已失效");
            }
        }
    }

    /** 只在银行对账固定写入及结果读回后签发。 */
    public static final class BankAuditProof {
        private final FundBusinessScope sourceScope;
        private final Thread owner = Thread.currentThread();
        private final BankAuditAction action;
        private final AuditEventIdentity sourceIdentity;
        private final String targetCode;
        private final String beforeSnapshot;
        private final String afterSnapshot;
        private final String occurredAtIso;
        private boolean claimed;

        private BankAuditProof(FundBusinessScope scope, BankAuditAction action, long reconciliationId, Long lineId,
            String beforeSnapshot, String afterSnapshot, Instant occurredAt) {
            boolean lineEvent = action == BankAuditAction.MATCH || action == BankAuditAction.ROUTE;
            if (scope == null || reconciliationId <= 0 || lineEvent != (lineId != null)
                || lineId != null && lineId <= 0) throw invalidReadback();
            scope.checkCurrentAction();
            this.sourceScope = scope;
            this.action = action;
            String key = Long.toString(reconciliationId);
            String child = lineId == null ? null : Long.toString(lineId);
            this.targetCode = action == BankAuditAction.ROUTE ? child : key;
            this.sourceIdentity = bankAuditIdentity(action, reconciliationId, lineId);
            this.beforeSnapshot = beforeSnapshot;
            this.afterSnapshot = afterSnapshot;
            this.occurredAtIso = occurredAt.truncatedTo(ChronoUnit.SECONDS).toString();
        }

        public FundBusinessScope sourceScope() { return sourceScope; }
        public String occurredAtIso() { return occurredAtIso; }
        public String beforeSnapshot() { return beforeSnapshot; }
        public String afterSnapshot() { return afterSnapshot; }
        public boolean isNewImport() { return action == BankAuditAction.IMPORT; }

        public boolean matches(String actionType, String targetType, String target) {
            return "银行对账".equals(targetType) && action.action.equals(actionType) && targetCode.equals(target);
        }

        public boolean allowsSourceAction(FundBusinessAction supplied) {
            return switch (action) {
                case IMPORT -> supplied == FundBusinessAction.RECONCILIATION_IMPORT;
                case MATCH -> supplied == FundBusinessAction.RECONCILIATION_MATCH || supplied == FundBusinessAction.ROUTE_TRANSACTION;
                case ROUTE -> supplied == FundBusinessAction.ROUTE_TRANSACTION;
                case COMPLETE -> supplied == FundBusinessAction.RECONCILIATION_COMPLETE;
            };
        }

        public AuditEventIdentity claimAuditSource() {
            if (Thread.currentThread() != owner || claimed) throw invalidReadback();
            claimed = true;
            return sourceIdentity;
        }
    }

    private BankReconciliationResult result(BankReconciliation reconciliation, FundBusinessScope scope) {
        List<BankMatchedItem> matched = new ArrayList<>();
        List<BankStatementLineResponse> bankUnmatched = new ArrayList<>();
        for (BankStatementLine line : statementLines(reconciliation)) {
            if (isBlank(line.matchedTransactionNo())) {
                bankUnmatched.add(BankStatementLineResponse.from(line));
            } else {
                matched.add(new BankMatchedItem(line.matchedTransactionNo(), line.statementLineId(), line.transactionDate(),
                    line.summary(), direction(line), amount(line), "自动/手动匹配"));
            }
        }
        Set<String> matchedTransactions = matched.stream().map(BankMatchedItem::transactionNo).collect(java.util.stream.Collectors.toSet());
        List<FundTransaction> transactions = scope == null ? fundRepository.findTransactions(reconciliation.tenantCode())
            : fundService.findTransactions(scope, reconciliation.tenantCode());
        List<FundTransactionResponse> companyUnmatched = transactions.stream()
            .filter(item -> item.year() == reconciliation.year() && item.month() == reconciliation.month())
            .filter(item -> Objects.equals(item.accountCode(), reconciliation.accountCode())
                || Objects.equals(item.fromAccountCode(), reconciliation.accountCode())
                || Objects.equals(item.toAccountCode(), reconciliation.accountCode()))
            .map(item -> FundTransactionResponse.from(item, reconciliation.accountCode()))
            .filter(item -> !matchedTransactions.contains(item.transactionNo()))
            .toList();
        return new BankReconciliationResult(reconciliation.reconciliationId(), reconciliation.tenantCode(), reconciliation.year(),
            reconciliation.month(), reconciliation.accountCode(), matched, companyUnmatched, bankUnmatched,
            companyBookBalance(reconciliation, scope), bankStatementBalance(reconciliation), reconciliation.completed(), reconciliation.adjustment());
    }

    private BankBalanceAdjustment adjustment(BankReconciliation reconciliation, FundBusinessScope scope) {
        if (reconciliation.statementLines() == null) throw badRequest(4751, "请导入银行对账单明细");
        BankReconciliationResult result = result(reconciliation, scope);
        BigDecimal companyBook = result.companyBookBalance();
        BigDecimal bankStatement = result.bankStatementBalance();
        BigDecimal bankReceived = result.bankUnmatched().stream().map(BankStatementLineResponse::incomeAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal bankPaid = result.bankUnmatched().stream().map(BankStatementLineResponse::expenseAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal companyReceived = result.companyUnmatched().stream().map(FundTransactionResponse::incomeAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal companyPaid = result.companyUnmatched().stream().map(FundTransactionResponse::expenseAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal adjustedCompany = companyBook.add(bankReceived).subtract(bankPaid);
        BigDecimal adjustedBank = bankStatement.add(companyReceived).subtract(companyPaid);
        return new BankBalanceAdjustment(reconciliation.reconciliationId(), companyBook, bankStatement, bankReceived, bankPaid,
            companyReceived, companyPaid, adjustedCompany, adjustedBank, adjustedCompany.subtract(adjustedBank));
    }

    private FundAccount requireBankAccount(String tenantCode, String accountCode, FundBusinessScope scope) {
        FundAccount account = (scope == null
            ? fundRepository.findAccount(tenantCode, accountCode)
            : fundService.findAccount(tenantCode, accountCode, scope))
            .orElseThrow(() -> new BusinessException(4710, "资金账户不存在", HttpStatus.NOT_FOUND));
        if (!account.enabled()) throw badRequest(4757, "银行账户已停用");
        if (!"BANK".equals(account.accountType())) throw badRequest(4758, "银行对账只能选择银行账户");
        return account;
    }

    private BankReconciliation requireReconciliation(FundBusinessScope scope, String tenantCode, long reconciliationId,
        boolean includeAdjustment) {
        BankReconciliation reconciliation = (scope == null
            ? reconciliationRepository.findById(reconciliationId)
            : mapper().find(scope, reconciliationId, includeAdjustment))
            .orElseThrow(() -> new BusinessException(4759, "银行对账记录不存在", HttpStatus.NOT_FOUND));
        if (!reconciliation.tenantCode().equals(tenantCode)) {
            throw new BusinessException(4404, "不能访问其他企业的银行对账记录", HttpStatus.FORBIDDEN);
        }
        return reconciliation;
    }

    private BankReconciliation requireReconciliationReadback(FundBusinessScope scope, BankReconciliation expected, boolean includeAdjustment) {
        var written = requireReconciliation(scope, expected.tenantCode(), expected.reconciliationId(), includeAdjustment);
        var expectedLines = statementLines(expected);
        var writtenLines = statementLines(written);
        if (expected.reconciliationId() != written.reconciliationId() || expected.year() != written.year()
            || expected.month() != written.month() || !Objects.equals(expected.accountCode(), written.accountCode())
            || expected.completed() != written.completed() || expectedLines.size() != writtenLines.size()
            || !sameAdjustment(expected.adjustment(), written.adjustment())) throw invalidReadback();
        for (int index = 0; index < expectedLines.size(); index++) {
            var left = expectedLines.get(index);
            var right = writtenLines.get(index);
            if (left.statementLineId() != right.statementLineId()
                || !Objects.equals(left.transactionDate(), right.transactionDate()) || !Objects.equals(left.summary(), right.summary())
                || !Objects.equals(left.bankSerialNo(), right.bankSerialNo())
                || !Objects.equals(left.matchedTransactionNo(), right.matchedTransactionNo())
                || !sameAmount(left.incomeAmount(), right.incomeAmount()) || !sameAmount(left.expenseAmount(), right.expenseAmount())
                || !sameAmount(left.balance(), right.balance())) throw invalidReadback();
        }
        return written;
    }

    private static boolean sameAdjustment(BankBalanceAdjustment before, BankBalanceAdjustment after) {
        if (before == null || after == null) return before == after;
        return before.reconciliationId() == after.reconciliationId()
            && sameAmount(before.companyBookBalance(), after.companyBookBalance())
            && sameAmount(before.bankStatementBalance(), after.bankStatementBalance())
            && sameAmount(before.bankReceivedCompanyUnreceived(), after.bankReceivedCompanyUnreceived())
            && sameAmount(before.bankPaidCompanyUnpaid(), after.bankPaidCompanyUnpaid())
            && sameAmount(before.companyReceivedBankUnreceived(), after.companyReceivedBankUnreceived())
            && sameAmount(before.companyPaidBankUnpaid(), after.companyPaidBankUnpaid())
            && sameAmount(before.adjustedCompanyBalance(), after.adjustedCompanyBalance())
            && sameAmount(before.adjustedBankBalance(), after.adjustedBankBalance())
            && sameAmount(before.difference(), after.difference());
    }

    private static boolean sameAmount(BigDecimal before, BigDecimal after) {
        return before == null ? after == null : after != null && before.compareTo(after) == 0;
    }

    private static TenantLifecycleFenceException invalidReadback() {
        return new TenantLifecycleFenceException("银行对账记录或明细读回不一致");
    }

    private BankStatementLine validateLine(BankStatementLineRequest request, long lineId) {
        BigDecimal income = value(request.incomeAmount());
        BigDecimal expense = value(request.expenseAmount());
        boolean hasIncome = income.compareTo(BigDecimal.ZERO) > 0;
        boolean hasExpense = expense.compareTo(BigDecimal.ZERO) > 0;
        if (request.transactionDate() == null) throw badRequest(4760, "银行交易日期不能为空");
        if (hasIncome == hasExpense) throw badRequest(4761, "收入金额和支出金额必须且只能填写一项");
        return new BankStatementLine(lineId, request.transactionDate(), text(request.summary()), income, expense,
            value(request.balance()), text(request.bankSerialNo()), "");
    }

    private boolean sameDirectionAndAmount(FundTransactionResponse transaction, BankStatementLine line) {
        return ("收入".equals(transaction.direction()) && line.incomeAmount().compareTo(transaction.incomeAmount()) == 0)
            || ("支出".equals(transaction.direction()) && line.expenseAmount().compareTo(transaction.expenseAmount()) == 0);
    }

    private BigDecimal companyBookBalance(BankReconciliation reconciliation, FundBusinessScope scope) {
        FundAccount account = requireBankAccount(reconciliation.tenantCode(), reconciliation.accountCode(), scope);
        return scope == null
            ? voucherService.postedBalance(reconciliation.tenantCode(), reconciliation.year(), account.subjectCode())
            : voucherService.postedBalanceForFundBusiness(scope, reconciliation.year(), account.subjectCode());
    }

    private BigDecimal bankStatementBalance(BankReconciliation reconciliation) {
        List<BankStatementLine> lines = reconciliation.statementLines();
        if (lines == null) return null;
        if (lines.isEmpty()) return BigDecimal.ZERO;
        return lines.get(lines.size() - 1).balance();
    }

    private List<BankStatementLine> statementLines(BankReconciliation reconciliation) {
        return reconciliation.statementLines() == null ? List.of() : reconciliation.statementLines();
    }

    private BigDecimal amount(BankStatementLine line) {
        return line.incomeAmount().compareTo(BigDecimal.ZERO) > 0 ? line.incomeAmount() : line.expenseAmount();
    }

    private String direction(BankStatementLine line) {
        return line.incomeAmount().compareTo(BigDecimal.ZERO) > 0 ? "收入" : "支出";
    }

    private BigDecimal value(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private String text(String value) {
        return value == null ? "" : value.trim();
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private FundBusinessScope writableScope(String tenantCode, FundBusinessAction action) {
        if (tableRoutes == null) return null;
        FundBusinessScope scope = tableRoutes.currentFundBusiness(tableRoutes.currentExclusiveWrite(), action);
        if (!tenantCode.equals(scope.getTenantCode())) {
            scope.close();
            throw new BusinessException(4404, "不能访问其他企业的银行对账记录", HttpStatus.FORBIDDEN);
        }
        return scope;
    }

    private FundBusinessScope readScope(String tenantCode) {
        if (tableRoutes == null) return null;
        FundBusinessScope scope = tableRoutes.currentFundBusiness(tenantCode, FundBusinessAction.RECONCILIATION_VIEW);
        if (!tenantCode.equals(scope.getTenantCode())) {
            scope.close();
            throw new BusinessException(4404, "不能访问其他企业的银行对账记录", HttpStatus.FORBIDDEN);
        }
        return scope;
    }

    private EnterpriseBankReconciliationMapper mapper() {
        if (reconciliationMapper == null) throw new IllegalStateException("企业银行对账固定Mapper未装配");
        return reconciliationMapper;
    }

    private void ensurePeriod(FundBusinessScope scope, String tenantCode, int year, int month, String action) {
        if (scope == null) periodService.ensureAccountingMutationAllowed(tenantCode, year, month, action);
        else periodService.ensureAccountingMutationAllowed(scope, year, month, action);
    }

    private BusinessException badRequest(int code, String message) {
        return new BusinessException(code, message, HttpStatus.BAD_REQUEST);
    }

    private void guardTenant(String tenantCode) {
        if (lifecycleWriteGuard != null) {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }

    private void audit(String action, String tenantCode, String targetType, String targetCode, Object before, Object after) {
        if (auditService != null) {
            auditService.record(tenantCode, action, targetType, targetCode, before, after);
        }
    }

    private TenantAssetFundBusinessAudit requireModuleAudit() {
        if (moduleAudit == null) throw new IllegalStateException("资金企业审计服务未装配");
        return moduleAudit;
    }

    private TenantBusinessAuditWriter.Context beginBankAudit(FundBusinessScope scope, String action, long targetId) {
        return scope == null ? null : requireModuleAudit().beginFund(scope, action, "银行对账", Long.toString(targetId));
    }

    private String reconciliationAuditSnapshot(BankReconciliation reconciliation) {
        var lines = statementLines(reconciliation);
        return AUDIT_JSON.createObjectNode().put("reconciliationId", Long.toString(reconciliation.reconciliationId()))
            .put("year", reconciliation.year()).put("month", reconciliation.month())
            .put("status", reconciliation.completed() ? "COMPLETED" : "OPEN").put("lineCount", lines.size())
            .put("matchedCount", lines.stream().filter(line -> !isBlank(line.matchedTransactionNo())).count()).toString();
    }

    private String statementMatchAuditSnapshot(long reconciliationId, BankStatementLine line) {
        var snapshot = AUDIT_JSON.createObjectNode().put("reconciliationId", Long.toString(reconciliationId))
            .put("statementLineId", Long.toString(line.statementLineId()));
        if (isBlank(line.matchedTransactionNo())) snapshot.put("status", "UNMATCHED");
        else snapshot.put("status", "MATCHED").put("transactionNo", line.matchedTransactionNo());
        return snapshot.toString();
    }
}
