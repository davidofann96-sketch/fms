package com.fms.initialbalance;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.auxiliary.AuxiliaryRuleDefinition.Dimension;
import com.fms.auxiliary.AuxiliaryRuleResponse;
import com.fms.auxiliary.AuxiliaryService;
import com.fms.auxiliary.AuxiliarySupplementEditorState;
import com.fms.auxiliary.AuxiliaryValueIdentity;
import com.fms.common.exception.BusinessException;
import com.fms.period.AccountingPeriodService;
import com.fms.period.AccountingPeriodService.InitialBalanceBookkeeping;
import com.fms.period.EnabledAccountingPeriodResponse;
import com.fms.subject.AccountingSubjectRepository;
import com.fms.subject.AccountingSubjectResponse;
import com.fms.subject.AccountingSubjectService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessAction;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.ExternalAccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessWriteScope;
import com.fms.tenant.TenantTableRouteService.BusinessWriteRoute;
import com.fms.tenant.TenantTableRouteService.InitialBalanceTrialScope;
import com.fms.tenant.TenantTableRouteService.ReportReadScope;
import com.fms.tenant.TenantTableRouteService.ReportWriteScope;
import com.fms.tenant.TenantTableRouteService.Route;
import com.fms.tenant.TenantTableRouteService.TrustedBusinessYearContext;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.dao.DataAccessException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class InitialBalanceService {
    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2);
    private static final BigDecimal MAX_BALANCE_AMOUNT = new BigDecimal("999999999999.999999");

    private final InitialBalanceRepository repository;
    private final AccountingSubjectRepository subjectRepository;
    private final AccountingSubjectService subjectService;
    private final AuxiliaryService auxiliaryService;
    private final AccountingPeriodService periodService;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final TenantTableRouteService routes;
    private final InitialBalanceMapper businessMapper;
    private final TenantBusinessAuditWriter businessAuditWriter;
    private final ObjectMapper auditJson;
    private final TransactionTemplate businessReadTransaction;
    private final TransactionTemplate businessWriteTransaction;
    private final TransactionTemplate importPreflightTransaction;
    private final TransactionTemplate importRowTransaction;
    private final ReentrantLock[] tenantYearLocks = new ReentrantLock[256];

    public InitialBalanceService(
        InitialBalanceRepository repository,
        AccountingSubjectRepository subjectRepository,
        AccountingSubjectService subjectService,
        AuxiliaryService auxiliaryService,
        AccountingPeriodService periodService,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        PlatformTransactionManager transactionManager
    ) {
        this(repository, subjectRepository, subjectService, auxiliaryService, periodService, lifecycleWriteGuard,
            transactionManager, null, null, null, new ObjectMapper().findAndRegisterModules());
    }

    @Autowired
    public InitialBalanceService(
        InitialBalanceRepository repository,
        AccountingSubjectRepository subjectRepository,
        AccountingSubjectService subjectService,
        AuxiliaryService auxiliaryService,
        AccountingPeriodService periodService,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        PlatformTransactionManager transactionManager,
        TenantTableRouteService routes,
        InitialBalanceMapper businessMapper,
        TenantBusinessAuditWriter businessAuditWriter,
        ObjectMapper auditJson
    ) {
        this.repository = repository;
        this.subjectRepository = subjectRepository;
        this.subjectService = subjectService;
        this.auxiliaryService = auxiliaryService;
        this.periodService = periodService;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.routes = routes;
        this.businessMapper = businessMapper;
        this.businessAuditWriter = businessAuditWriter;
        this.auditJson = Objects.requireNonNull(auditJson);
        this.businessReadTransaction = transactionTemplate(transactionManager, true);
        this.businessWriteTransaction = transactionTemplate(transactionManager, false);
        this.importPreflightTransaction = new TransactionTemplate(transactionManager);
        this.importPreflightTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        this.importPreflightTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.importRowTransaction = new TransactionTemplate(transactionManager);
        this.importRowTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        this.importRowTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        for (int index = 0; index < tenantYearLocks.length; index++) {
            tenantYearLocks[index] = new ReentrantLock();
        }
    }

    private TransactionTemplate transactionTemplate(PlatformTransactionManager transactionManager, boolean readOnly) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        template.setReadOnly(readOnly);
        return template;
    }

    public InitialBalanceListResponse list(String tenantCode, int year, String category, String keyword, String auxiliaryStatus) {
        return routed() ? businessReadTransaction.execute(status -> listBusiness(tenantCode, year,
            AccountingBusinessAction.BALANCE_VIEW, category, keyword, auxiliaryStatus))
            : businessReadTransaction.execute(status -> listLegacy(tenantCode, year, category, keyword, auxiliaryStatus, true));
    }

    public record AuxiliarySupplementReadBalance(String periodId, String stableSubjectId, InitialBalanceRowResponse row) { }

    public List<AuxiliarySupplementReadBalance> auxiliarySupplementReadBalances(String tenantCode, int year, String versionCode) {
        requireBusinessDependencies();
        return businessReadTransaction.execute(status -> {
            Route route = routes.currentView();
            var action = AccountingBusinessAction.BALANCE_VIEW;
            var trustedYear = routes.resolveAccountingBusinessYear(route, action, year);
            try (var scope = routes.currentAccountingBusinessRead(route, action, trustedYear)) {
                requireTenant(scope, tenantCode);
                var balances = projectBusinessBalances(scope, null, null, null);
                if (balances.response().sealed()) return List.of();
                List<AuxiliarySupplementReadBalance> rows = new ArrayList<>();
                for (var row : balances.response().rows()) {
                    var record = balances.records().get(row.subjectCode());
                    if (!row.editable() || record == null || !versionCode.equals(record.versionCode())
                        || !balances.period().periodId().equals(record.periodId())) continue;
                    var version = balances.versions().get(record.versionCode());
                    var source = version == null ? null : version.subjects().get(row.subjectCode());
                    var target = balances.targets().get(row.subjectCode());
                    if (source == null || source.stableSubjectId() == null || target == null
                        || !source.stableSubjectId().equals(target.stableSubjectId())) continue;
                    rows.add(new AuxiliarySupplementReadBalance(record.periodId(), source.stableSubjectId(), row));
                }
                return List.copyOf(rows);
            }
        });
    }

    /** Read-only initial-balance projection for an authenticated external API principal. */
    public InitialBalanceListResponse listForExternal(String tenantCode, int year) {
        if (routes != null) throw new IllegalStateException("外部期初读取必须使用可信会计业务读取作用域");
        return businessReadTransaction.execute(status -> listLegacy(tenantCode, year, null, null, null, false));
    }

    /** Fixed-table projection bound to the external signature principal and requested accounting year. */
    public InitialBalanceListResponse listForExternal(ExternalAccountingBusinessReadScope scope, int year) {
        if (scope == null || scope.getYear() != year || businessMapper == null) {
            throw new TenantLifecycleFenceException("外部期初读取作用域无效");
        }
        return businessReadTransaction.execute(status -> listExternal(scope, year));
    }

    public InitialBalanceListResponse listForReport(ReportReadScope scope, int year) {
        return projectReportBalances(scope, year).response();
    }

    public InitialBalanceListResponse listForReport(ReportWriteScope scope, int year) {
        return projectReportBalances(scope, year).response();
    }

    private InitialBalanceListResponse listExternal(ExternalAccountingBusinessReadScope scope, int year) {
        EnabledAccountingPeriodResponse period = periodService.enabledPeriod(scope);
        List<AccountingSubjectResponse> subjects = subjectService.findExternalBusinessSubjects(scope);
        Map<String, AccountingSubjectResponse> byCode = indexSubjects(subjects, scope.getTenantCode(), year,
            scope.getVersionCode());
        List<InitialBalanceMainRow> mainRows = businessMapper.findExternalRecords(scope, year, period.periodId());
        List<InitialBalanceDetailRow> detailRows = businessMapper.findExternalDetails(scope, year, period.periodId());
        InitialBalanceYearStateRow state = businessMapper.findExternalYearState(scope, year);
        if (mainRows == null || state != null && (state.getYear() != year
            || nullableFlag(state.getSealed()) == TenantBusinessAuditWriter.NullableFlagValue.INVALID
            || nullableFlag(state.getBalanced()) == TenantBusinessAuditWriter.NullableFlagValue.INVALID)) {
            throw new TenantLifecycleFenceException("外部期初年度状态无法核实");
        }
        boolean sealed = state != null && Integer.valueOf(1).equals(state.getSealed());
        boolean trialed = state != null && Integer.valueOf(1).equals(state.getBalanced());
        Map<String, List<InitialBalanceDetailRecord>> detailsBySubject = businessDetails(detailRows, year,
            period.periodId(), mainRows);
        var combinationsBySubject = combinationFacts(businessMapper.findCombinations(scope, year, period.periodId()), mainRows);
        Map<String, InitialBalanceRecord> records = new HashMap<>();
        Set<String> seenSubjects = new HashSet<>();
        for (InitialBalanceMainRow main : mainRows) {
            if (main == null || main.getYear() != year || !period.periodId().equals(main.getPeriodId())
                || main.getSubjectCode() == null || main.getSubjectCode().isBlank()
                || main.getDebitAmount() == null || main.getCreditAmount() == null
                || !byCode.containsKey(main.getSubjectCode())
                || !seenSubjects.add(main.getSubjectCode())) {
                throw new TenantLifecycleFenceException("外部期初主档事实无法核实");
            }
            int detailsIsNull = main.getDetailsIsNull() == null ? -1 : main.getDetailsIsNull();
            List<InitialBalanceDetailRecord> details = detailsBySubject.getOrDefault(main.getSubjectCode(), List.of());
            if ((detailsIsNull != 0 && detailsIsNull != 1) || (detailsIsNull == 1 && !details.isEmpty())) {
                throw new TenantLifecycleFenceException("外部期初辅助明细原值无法核实");
            }
            var record = new InitialBalanceRecord(scope.getTenantCode(), year,
                main.getVersionCode(), main.getPeriodId(), main.getSubjectCode(), main.getDebitAmount(),
                main.getCreditAmount(), main.getInitialDate(), main.getRemark(), detailsIsNull == 1 ? null : details,
                main.getBalanceDirection(), null, combinationsBySubject.get(main.getSubjectCode()));
            validateStoredCombinations(record);
            records.put(main.getSubjectCode(), record);
        }
        List<InitialBalanceRowResponse> rows = subjects.stream()
            .map(subject -> businessRow(subject, subjects, records.get(subject.subjectCode()), records, sealed)).toList();
        BigDecimal debitTotal = rows.stream().filter(InitialBalanceRowResponse::leaf)
            .map(row -> records.get(row.subjectCode())).filter(Objects::nonNull)
            .map(InitialBalanceRecord::debitAmount).reduce(ZERO, BigDecimal::add);
        BigDecimal creditTotal = rows.stream().filter(InitialBalanceRowResponse::leaf)
            .map(row -> records.get(row.subjectCode())).filter(Objects::nonNull)
            .map(InitialBalanceRecord::creditAmount).reduce(ZERO, BigDecimal::add);
        BigDecimal difference = debitTotal.subtract(creditTotal).abs();
        return new InitialBalanceListResponse(scope.getTenantCode(), year, period.periodCode(), sealed, trialed, rows,
            new InitialBalanceSummaryResponse(debitTotal, creditTotal, difference, difference.signum() == 0));
    }

    public InitialBalanceListResponse listForLedgerBalance(String tenantCode, int year) {
        return routed() ? businessReadTransaction.execute(status -> listBusiness(tenantCode, year,
            AccountingBusinessAction.LEDGER_BALANCE_VIEW, null, null, null))
            : businessReadTransaction.execute(status -> listLegacy(tenantCode, year, null, null, null, true));
    }

    public InitialBalanceListResponse listForLedgerGeneral(String tenantCode, int year) {
        return routed() ? businessReadTransaction.execute(status -> listBusiness(tenantCode, year,
            AccountingBusinessAction.LEDGER_GENERAL_VIEW, null, null, null))
            : businessReadTransaction.execute(status -> listLegacy(tenantCode, year, null, null, null, true));
    }

    public record LedgerOpening(Integer month, List<InitialBalanceRowResponse> rows,
        Map<Integer, AccountingPeriodService.LedgerPeriod> periods,
        Map<String, List<InitialBalanceCombination>> sourceCombinations,
        AccountingPeriodService.InitialBalanceBookkeeping bookkeeping) {
        public LedgerOpening(Integer month, List<InitialBalanceRowResponse> rows,
            Map<Integer, AccountingPeriodService.LedgerPeriod> periods,
            Map<String, List<InitialBalanceCombination>> sourceCombinations) {
            this(month, rows, periods, sourceCombinations, null);
        }
        public LedgerOpening(Integer month, List<InitialBalanceRowResponse> rows,
            Map<Integer, AccountingPeriodService.LedgerPeriod> periods) {
            this(month, rows, periods, Map.of());
        }
        public LedgerOpening(List<InitialBalanceRowResponse> rows) { this(null, rows, Map.of()); }
    }

    /** 按已封存的启用期间和原辅助分配读取账簿期初。 */
    public LedgerOpening openingForLedger(AccountingBusinessReadScope scope, Integer requestedStart,
        String dimensionCode, String dimensionValueCode) {
        return openingForLedger(scope, requestedStart, dimensionCode, dimensionValueCode, false);
    }

    /** 按身份查询目前只采用当前已核版本的期初，换版承接须有04的完整来源证明。 */
    public LedgerOpening openingForLedger(AccountingBusinessReadScope scope, Integer requestedStart,
        String dimensionCode, String dimensionValueCode, boolean requireCurrentVersion) {
        return openingForLedger(scope, requestedStart, dimensionCode, dimensionValueCode, requireCurrentVersion, LedgerAuxiliaryMatch.BY_CODE);
    }

    public enum LedgerAuxiliaryMatch { BY_CODE, BY_STABLE_VALUE, NO_VALUES }

    public LedgerOpening openingForLedger(AccountingBusinessReadScope scope, Integer requestedStart,
        String dimensionCode, String dimensionValueCode, boolean requireCurrentVersion, LedgerAuxiliaryMatch auxiliaryMatch) {
        return openingForLedger(scope, requestedStart, dimensionCode, dimensionValueCode, requireCurrentVersion,
            auxiliaryMatch, Set.of());
    }

    public LedgerOpening openingForLedger(AccountingBusinessReadScope scope, Integer requestedStart,
        String dimensionCode, String dimensionValueCode, boolean requireCurrentVersion, LedgerAuxiliaryMatch auxiliaryMatch,
        Set<String> stableValueIds) {
        if (scope == null || businessMapper == null) {
            throw new TenantLifecycleFenceException("账簿期初读取作用域无效");
        }
        if (requestedStart != null && (requestedStart < 1 || requestedStart > 12)
            || dimensionCode == null && dimensionValueCode != null || auxiliaryMatch == null || stableValueIds == null
            || auxiliaryMatch != LedgerAuxiliaryMatch.BY_CODE && (dimensionCode == null || dimensionValueCode != null)) {
            throw new BusinessException(400101, "账簿期初期间或辅助筛选无效", HttpStatus.BAD_REQUEST);
        }
        return businessReadTransaction.execute(status -> ledgerBalanceRows(scope, requestedStart, dimensionCode,
            dimensionValueCode, requireCurrentVersion, auxiliaryMatch, Set.copyOf(stableValueIds)));
    }

    private boolean routed() {
        return routes != null;
    }

    private InitialBalanceListResponse listLegacy(String tenantCode, int year, String category, String keyword,
        String auxiliaryStatus, boolean verifySource) {
        boolean lockHeldBefore = hasTenantYearLock(tenantCode, year);
        try {
            if (lifecycleWriteGuard != null) lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
            EnabledAccountingPeriodResponse period = enabledPeriod(tenantCode, year);
            List<AccountingSubjectResponse> subjects = subjectService.tree(tenantCode, year).subjects();
            Map<String, AccountingSubjectResponse> byCode = indexSubjects(subjects);
            List<InitialBalanceRecord> storedRecords = repository.findByTenantYearAndPeriod(tenantCode, year, period.periodId());
            if (verifySource) {
                Map<String, List<AccountingSubjectResponse>> sourceVersions = new HashMap<>();
                for (InitialBalanceRecord stored : storedRecords) {
                    if (stored.versionCode() == null || stored.versionCode().isBlank()) {
                        throw new TenantLifecycleFenceException("期初来源版本无法核实");
                    }
                    List<AccountingSubjectResponse> sourceSubjects = sourceVersions.computeIfAbsent(stored.versionCode(),
                        versionCode -> {
                            if (subjectRepository.findByTenantYearAndVersion(tenantCode, year, versionCode).isEmpty()) {
                                throw new TenantLifecycleFenceException("期初来源版本无法核实");
                            }
                            return subjectService.tree(tenantCode, year, versionCode).subjects();
                        });
                    AccountingSubjectResponse source = sourceSubjects.stream()
                        .filter(item -> stored.subjectCode().equals(item.subjectCode())).findFirst().orElse(null);
                    requireCompatibleSubject(source, byCode.get(stored.subjectCode()));
                }
            }
            List<InitialBalanceRowResponse> rows = storedRecords.stream()
                .map(record -> row(byCode.get(record.subjectCode()), subjects, record, period.periodId()))
                .filter(value -> matches(value, category, keyword, auxiliaryStatus))
                .toList();
            BigDecimal debitTotal = rows.stream().filter(InitialBalanceRowResponse::leaf)
                .map(InitialBalanceRowResponse::debitAmount).reduce(ZERO, BigDecimal::add);
            BigDecimal creditTotal = rows.stream().filter(InitialBalanceRowResponse::leaf)
                .map(InitialBalanceRowResponse::creditAmount).reduce(ZERO, BigDecimal::add);
            BigDecimal difference = debitTotal.subtract(creditTotal).abs();
            return new InitialBalanceListResponse(tenantCode, year, period.periodCode(),
                repository.isSealed(tenantCode, year), repository.isTrialed(tenantCode, year), rows,
                new InitialBalanceSummaryResponse(debitTotal, creditTotal, difference, difference.compareTo(ZERO) == 0));
        } finally {
            if (!lockHeldBefore) markTenantYearLockReleaseReady(tenantCode, year);
        }
    }

    private InitialBalanceListResponse listBusiness(String tenantCode, int year, AccountingBusinessAction action,
        String category, String keyword, String auxiliaryStatus) {
        requireBusinessDependencies();
        Route route = routes.currentView();
        TrustedBusinessYearContext trustedYear = routes.resolveAccountingBusinessYear(route, action, year);
        try (AccountingBusinessReadScope scope = routes.currentAccountingBusinessRead(route, action, trustedYear)) {
            requireTenant(scope, tenantCode);
            var balances = projectBusinessBalances(scope, category, keyword, auxiliaryStatus);
            return action == AccountingBusinessAction.BALANCE_VIEW
                ? withParentBalanceRows(balances) : balances.response();
        }
    }

    private static InitialBalanceListResponse withParentBalanceRows(BusinessBalanceRead balances) {
        var response = balances.response();
        var displayed = new LinkedHashMap<String, InitialBalanceRowResponse>();
        var parentBalances = new LinkedHashMap<String, BalanceAmounts>();
        for (var row : response.rows()) {
            displayed.put(row.subjectCode(), row);
            if (!row.leaf()) continue;
            var amounts = new BalanceAmounts(row.debitAmount(), row.creditAmount());
            var visited = new HashSet<String>();
            visited.add(row.subjectCode());
            for (String code = row.parentCode(); code != null && !code.isBlank();) {
                var parent = balances.targets().get(code);
                if (parent == null || parent.leaf() || !visited.add(code)) {
                    throw new TenantLifecycleFenceException("期初科目父链无法核实");
                }
                parentBalances.merge(code, amounts, BalanceAmounts::plus);
                code = parent.parentCode();
            }
        }
        if (parentBalances.isEmpty()) return response;
        parentBalances.forEach((code, amounts) -> {
            var parent = balances.targets().get(code);
            displayed.put(code, new InitialBalanceRowResponse(parent.tenantCode(), parent.year(), code,
                parent.subjectName(), parent.parentCode(), parent.category(), parent.direction(), parent.level(),
                parent.enabled(), false, false, amounts.debit(), amounts.credit(), "—", null, "", List.of()));
        });
        var rows = balances.subjects().stream().map(subject -> displayed.get(subject.subjectCode()))
            .filter(Objects::nonNull).toList();
        return new InitialBalanceListResponse(response.tenantCode(), response.year(), response.enabledPeriodCode(),
            response.sealed(), response.trialed(), rows, response.summary(), response.bookkeeping());
    }

    private record BalanceAmounts(BigDecimal debit, BigDecimal credit) {
        BalanceAmounts plus(BalanceAmounts other) {
            return new BalanceAmounts(debit.add(other.debit), credit.add(other.credit));
        }
    }

    private BusinessBalanceRead projectBusinessBalances(AccountingBusinessReadScope scope,
        String category, String keyword, String auxiliaryStatus) {
        return projectBusinessBalances(scope, category, keyword, auxiliaryStatus, null);
    }

    private BusinessBalanceRead projectBusinessBalances(AccountingBusinessReadScope scope,
        String category, String keyword, String auxiliaryStatus, BusinessWriteContext failureContext) {
        InitialBalanceYearStateRow state = businessMapper.findBusinessYearState(scope);
        if (failureContext != null) failureContext.originalFlags(state);
        var anchor = scope.usesInitialBalanceAnchor() ? periodService.initialBalancePeriod(scope,
            state != null && Integer.valueOf(1).equals(state.getSealed())) : null;
        var period = anchor == null ? periodService.enabledPeriod(scope) : anchor.period();
        List<AccountingSubjectResponse> subjects = subjectService.findBusinessSubjects(scope);
        Map<String, AccountingSubjectResponse> targets = indexSubjects(subjects, scope.getTenantCode(),
            scope.getYear(), scope.getVersionCode());
        List<InitialBalanceMainRow> mainRows = businessMapper.findBusinessRecords(scope, period.periodId());
        List<InitialBalanceDetailRow> detailRows = businessMapper.findBusinessDetails(scope, period.periodId());
        return projectBalanceFacts(scope.getTenantCode(), scope.getYear(), scope.getVersionCode(), period,
            subjects, targets, mainRows, detailRows, businessMapper.findCombinations(scope, period.periodId()),
            state, () -> auxiliaryService.rules(scope, scope.getVersionCode()),
            versionCode -> {
                List<AccountingSubjectResponse> sourceSubjects = subjectService.findBusinessSubjects(scope, versionCode);
                return new VersionFacts(indexSubjects(sourceSubjects, scope.getTenantCode(), scope.getYear(), versionCode),
                    auxiliaryService.rules(scope, versionCode));
            }, category, keyword, auxiliaryStatus, anchor == null ? null : anchor.bookkeeping());
    }

    private LedgerOpening ledgerBalanceRows(AccountingBusinessReadScope scope, Integer requestedStart,
        String dimensionCode, String dimensionValueCode, boolean requireCurrentVersion, LedgerAuxiliaryMatch auxiliaryMatch,
        Set<String> stableValueIds) {
        String tenantCode = scope.getTenantCode();
        int year = scope.getYear();
        String versionCode = scope.getVersionCode();
        EnabledAccountingPeriodResponse period = periodService.enabledPeriod(scope);
        var bookkeeping = scope.readsLedgerBookkeeping() ? periodService.ledgerBookkeeping(scope) : null;
        var yearOpening = java.time.YearMonth.of(year, period.month());
        if (bookkeeping != null && "BALANCE_MIGRATION".equals(bookkeeping.migrationMode())) {
            var start = java.time.YearMonth.parse(bookkeeping.bookStartPeriod());
            if (year < start.getYear() || year == start.getYear() && !yearOpening.equals(start)) {
                throw new BusinessException(409104, "余额迁移明细起始期与年度启用来源不一致", HttpStatus.CONFLICT);
            }
        }
        if (requestedStart != null && requestedStart < period.month()) {
            throw new BusinessException(409104, "所选范围早于已核实的账簿明细起始期间 " + yearOpening
                + "，缺少对应月份的账簿来源", HttpStatus.CONFLICT);
        }
        var periods = periodService.ledgerPeriods(scope);
        var enabled = periods.get(period.month());
        if (enabled == null || !period.periodId().equals(enabled.id()) || !period.startDate().equals(enabled.startDate())
            || !period.endDate().equals(enabled.endDate())) {
            throw new BusinessException(409104, "账簿启用期间的日期或身份来源无法核实", HttpStatus.CONFLICT);
        }
        requireSealedLedgerOpening(businessMapper.findBusinessYearState(scope), year);
        List<AccountingSubjectResponse> subjects = subjectService.findBusinessSubjects(scope);
        Map<String, AccountingSubjectResponse> targets = indexSubjects(subjects, tenantCode, year, versionCode);
        List<InitialBalanceMainRow> mainRows = businessMapper.findBusinessRecords(scope, period.periodId());
        List<InitialBalanceDetailRow> detailRows = businessMapper.findBusinessDetails(scope, period.periodId());
        if (mainRows == null || detailRows == null) {
            throw new TenantLifecycleFenceException("账簿期初事实无法核实");
        }
        Map<String, List<InitialBalanceDetailRecord>> detailsBySubject =
            businessDetails(detailRows, scope, period, mainRows);
        var combinationsBySubject = combinationFacts(businessMapper.findCombinations(scope, period.periodId()), mainRows);
        Map<String, InitialBalanceRecord> records = new HashMap<>();
        Map<String, Map<String, AccountingSubjectResponse>> sourceVersions = new HashMap<>();
        Set<String> seenSubjects = new HashSet<>();
        BigDecimal openingDebit = ZERO;
        BigDecimal openingCredit = ZERO;
        for (InitialBalanceMainRow main : mainRows) {
            if (main == null || main.getYear() != year || !period.periodId().equals(main.getPeriodId())
                || main.getSubjectCode() == null || main.getSubjectCode().isBlank()
                || main.getVersionCode() == null || main.getVersionCode().isBlank()
                || main.getDebitAmount() == null || main.getCreditAmount() == null || main.getInitialDate() == null
                || main.getRemark() == null || main.getDebitAmount().signum() < 0 || main.getCreditAmount().signum() < 0
                || !period.startDate().equals(main.getInitialDate()) || !seenSubjects.add(main.getSubjectCode())) {
                throw new TenantLifecycleFenceException("账簿期初主档事实无法核实");
            }
            int detailsIsNull = main.getDetailsIsNull() == null ? -1 : main.getDetailsIsNull();
            List<InitialBalanceDetailRecord> details = detailsBySubject.getOrDefault(main.getSubjectCode(), List.of());
            if ((detailsIsNull != 0 && detailsIsNull != 1) || detailsIsNull == 1 && !details.isEmpty()) {
                throw new TenantLifecycleFenceException("账簿期初辅助明细原值无法核实");
            }
            if (requireCurrentVersion && !versionCode.equals(main.getVersionCode())) {
                throw new BusinessException(409104, "账簿期初跨版本科目承接尚无法核实", HttpStatus.CONFLICT);
            }
            Map<String, AccountingSubjectResponse> sourceSubjects = sourceVersions.computeIfAbsent(
                main.getVersionCode(), sourceVersion -> sourceVersion.equals(versionCode)
                    ? targets : indexSubjects(subjectService.findBusinessSubjects(scope, sourceVersion),
                        tenantCode, year, sourceVersion));
            requireCompatibleSubject(sourceSubjects.get(main.getSubjectCode()), targets.get(main.getSubjectCode()), false);
            InitialBalanceRecord record = new InitialBalanceRecord(tenantCode, year, main.getVersionCode(),
                main.getPeriodId(), main.getSubjectCode(), main.getDebitAmount(), main.getCreditAmount(),
                main.getInitialDate(), main.getRemark(), detailsIsNull == 1 ? null : details,
                main.getBalanceDirection(), null, combinationsBySubject.get(main.getSubjectCode()));
            validateStoredCombinations(record);
            validateLedgerBalanceAmounts(record, details);
            openingDebit = openingDebit.add(record.debitAmount());
            openingCredit = openingCredit.add(record.creditAmount());
            if (dimensionCode != null && !record.combinations().isEmpty()) {
                var selected = selectLedgerCombinations(record, dimensionCode, dimensionValueCode, auxiliaryMatch, stableValueIds);
                BigDecimal amount = combinationTotal(selected);
                boolean debitSide = "借".equals(record.balanceDirection());
                record = new InitialBalanceRecord(tenantCode, year, main.getVersionCode(), main.getPeriodId(),
                    main.getSubjectCode(), debitSide ? amount : ZERO, debitSide ? ZERO : amount,
                    main.getInitialDate(), main.getRemark(), List.of(), record.balanceDirection(), null, selected);
            } else if (dimensionCode != null) {
                if (auxiliaryMatch != LedgerAuxiliaryMatch.NO_VALUES && record.details() == null
                    && (record.debitAmount().signum() != 0 || record.creditAmount().signum() != 0)) {
                    throw new BusinessException(409104, "账簿期初的辅助分配来源缺失", HttpStatus.CONFLICT);
                }
                var selected = details.stream().filter(detail -> dimensionCode.equals(detail.dimCode())
                    && (dimensionValueCode == null || dimensionValueCode.equals(detail.valueCode()))).toList();
                if (auxiliaryMatch == LedgerAuxiliaryMatch.BY_STABLE_VALUE && selected.stream().anyMatch(detail ->
                    detail.debitAmount().signum() != 0 || detail.creditAmount().signum() != 0)) {
                    throw new BusinessException(409104, "账簿期初缺少所选维度的稳定值分配来源", HttpStatus.CONFLICT);
                }
                if (auxiliaryMatch != LedgerAuxiliaryMatch.BY_CODE) selected = List.of();
                var debit = selected.stream().map(InitialBalanceDetailRecord::debitAmount).reduce(ZERO, BigDecimal::add);
                var credit = selected.stream().map(InitialBalanceDetailRecord::creditAmount).reduce(ZERO, BigDecimal::add);
                record = new InitialBalanceRecord(tenantCode, year, main.getVersionCode(), main.getPeriodId(),
                    main.getSubjectCode(), debit, credit, main.getInitialDate(), main.getRemark(), selected,
                    main.getBalanceDirection(), null);
            }
            records.put(record.subjectCode(), record);
        }
        if (detailsBySubject.keySet().stream().anyMatch(subjectCode -> !records.containsKey(subjectCode))) {
            throw new TenantLifecycleFenceException("账簿期初存在孤立辅助明细");
        }
        if (openingDebit.compareTo(openingCredit) != 0) {
            throw new BusinessException(409104, "已封存期初的原始借贷金额不平衡", HttpStatus.CONFLICT);
        }
        if (!period.equals(periodService.enabledPeriod(scope))) {
            throw new BusinessException(409102, "账簿启用期间已变化，请重新查询", HttpStatus.CONFLICT);
        }
        if (scope.readsLedgerBookkeeping() && !Objects.equals(bookkeeping, periodService.ledgerBookkeeping(scope))) {
            throw new BusinessException(409102, "账簿建账来源已变化，请重新查询", HttpStatus.CONFLICT);
        }
        requireSealedLedgerOpening(businessMapper.findBusinessYearState(scope), year);
        return new LedgerOpening(period.month(), subjects.stream().map(subject -> businessRow(subject, subjects,
            records.get(subject.subjectCode()), records, true)).toList(), periods, Map.copyOf(combinationsBySubject), bookkeeping);
    }

    private void requireSealedLedgerOpening(InitialBalanceYearStateRow state, int year) {
        if (state == null || state.getYear() != year || !Integer.valueOf(1).equals(state.getSealed())
            || !Integer.valueOf(1).equals(state.getBalanced())) {
            throw new BusinessException(409104, "账簿缺少已试算并封存的期初来源", HttpStatus.CONFLICT);
        }
    }

    private void validateLedgerBalanceAmounts(InitialBalanceRecord record,
        List<InitialBalanceDetailRecord> details) {
        if (details.isEmpty()) return;
        BigDecimal debit = details.stream().map(InitialBalanceDetailRecord::debitAmount).reduce(ZERO, BigDecimal::add);
        BigDecimal credit = details.stream().map(InitialBalanceDetailRecord::creditAmount).reduce(ZERO, BigDecimal::add);
        if (debit.compareTo(record.debitAmount()) != 0 || credit.compareTo(record.creditAmount()) != 0) {
            throw new TenantLifecycleFenceException("账簿期初辅助明细金额与主档不一致");
        }
    }

    private List<InitialBalanceCombination> selectLedgerCombinations(InitialBalanceRecord record, String dimensionCode,
        String dimensionValueCode, LedgerAuxiliaryMatch match, Set<String> stableValueIds) {
        if (match == LedgerAuxiliaryMatch.NO_VALUES) return List.of();
        if (match == LedgerAuxiliaryMatch.BY_STABLE_VALUE && stableValueIds.isEmpty()) {
            throw new BusinessException(409104, "缺少账簿期初筛选的稳定辅助值", HttpStatus.CONFLICT);
        }
        return record.combinations().stream().filter(combination -> combination.items().stream()
            .anyMatch(item -> dimensionCode.equals(item.dimTypeId()) && (!stableValueIds.isEmpty()
                ? stableValueIds.contains(item.valueId()) : dimensionValueCode == null || dimensionValueCode.equals(item.valueCode()))))
            .toList();
    }

    private BusinessBalanceRead projectReportBalances(ReportReadScope scope, int year) {
        if (scope == null || businessMapper == null) throw new TenantLifecycleFenceException("报表期初读取作用域无效");
        EnabledAccountingPeriodResponse period = periodService.enabledPeriod(scope, year);
        AccountingSubjectService.ReportBusinessSubjects current = subjectService.reportBusinessSubjects(scope, year);
        List<AccountingSubjectResponse> subjects = current.subjects();
        Map<String, AccountingSubjectResponse> targets = current.versionCode() == null
            ? indexSubjects(subjects) : indexSubjects(subjects, scope.getTenantCode(), year, current.versionCode());
        List<InitialBalanceMainRow> mainRows = businessMapper.findReportRecords(scope, year, period.periodId());
        List<InitialBalanceDetailRow> detailRows = businessMapper.findReportDetails(scope, year, period.periodId());
        InitialBalanceYearStateRow state = businessMapper.findReportYearState(scope, year);
        return projectBalanceFacts(scope.getTenantCode(), year, current.versionCode(), period, subjects,
            targets, mainRows, detailRows, businessMapper.findCombinations(scope, year, period.periodId()), state,
            () -> current.versionCode() == null ? List.of() : auxiliaryService.rules(scope, current.versionCode()),
            versionCode -> reportVersionFacts(scope, year, versionCode), null, null, null, null);
    }

    private BusinessBalanceRead projectReportBalances(ReportWriteScope scope, int year) {
        if (scope == null || businessMapper == null) throw new TenantLifecycleFenceException("报表事务内期初读取作用域无效");
        EnabledAccountingPeriodResponse period = periodService.enabledPeriod(scope, year);
        AccountingSubjectService.ReportBusinessSubjects current = subjectService.reportBusinessSubjects(scope, year);
        List<AccountingSubjectResponse> subjects = current.subjects();
        Map<String, AccountingSubjectResponse> targets = current.versionCode() == null
            ? indexSubjects(subjects) : indexSubjects(subjects, scope.getTenantCode(), year, current.versionCode());
        List<InitialBalanceMainRow> mainRows = businessMapper.findReportRecords(scope, year, period.periodId());
        List<InitialBalanceDetailRow> detailRows = businessMapper.findReportDetails(scope, year, period.periodId());
        InitialBalanceYearStateRow state = businessMapper.findReportYearState(scope, year);
        return projectBalanceFacts(scope.getTenantCode(), year, current.versionCode(), period, subjects,
            targets, mainRows, detailRows, businessMapper.findCombinations(scope, year, period.periodId()), state,
            () -> current.versionCode() == null ? List.of() : auxiliaryService.rules(scope, current.versionCode()),
            versionCode -> reportVersionFacts(scope, year, versionCode), null, null, null, null);
    }

    private VersionFacts reportVersionFacts(ReportReadScope scope, int year, String versionCode) {
        List<AccountingSubjectResponse> sourceSubjects = subjectService.findReportSubjects(scope, year, versionCode);
        return new VersionFacts(indexSubjects(sourceSubjects, scope.getTenantCode(), year, versionCode),
            auxiliaryService.rules(scope, versionCode));
    }

    private VersionFacts reportVersionFacts(ReportWriteScope scope, int year, String versionCode) {
        List<AccountingSubjectResponse> sourceSubjects = subjectService.findReportSubjects(scope, year, versionCode);
        return new VersionFacts(indexSubjects(sourceSubjects, scope.getTenantCode(), year, versionCode),
            auxiliaryService.rules(scope, versionCode));
    }

    private BusinessBalanceRead projectBalanceFacts(String tenantCode, int year, String versionCode,
        EnabledAccountingPeriodResponse period, List<AccountingSubjectResponse> subjects,
        Map<String, AccountingSubjectResponse> targets, List<InitialBalanceMainRow> mainRows,
        List<InitialBalanceDetailRow> detailRows, List<InitialBalanceCombination.Row> combinationRows,
        InitialBalanceYearStateRow state,
        Supplier<List<AuxiliaryService.BusinessRule>> targetRulesSupplier,
        Function<String, VersionFacts> sourceFactsLoader, String category, String keyword, String auxiliaryStatus,
        InitialBalanceBookkeeping bookkeeping) {
        if (state != null && (state.getYear() != year
            || nullableFlag(state.getSealed()) == TenantBusinessAuditWriter.NullableFlagValue.INVALID
            || nullableFlag(state.getBalanced()) == TenantBusinessAuditWriter.NullableFlagValue.INVALID)) {
            throw new TenantLifecycleFenceException("期初年度状态无法核实");
        }
        boolean sealed = state != null && Integer.valueOf(1).equals(state.getSealed());
        boolean trialed = state != null && Integer.valueOf(1).equals(state.getBalanced());
        Map<String, List<InitialBalanceDetailRecord>> detailsBySubject =
            businessDetails(detailRows, year, period.periodId(), mainRows);
        var combinationsBySubject = combinationFacts(combinationRows, mainRows);
        Map<String, InitialBalanceRecord> records = new HashMap<>();
        Map<String, VersionFacts> versions = new HashMap<>();
        List<AuxiliaryService.BusinessRule> targetRules = targetRulesSupplier.get();
        if (targetRules == null) throw new TenantLifecycleFenceException("辅助规则读取结果无效");
        VersionFacts targetFacts = new VersionFacts(targets, targetRules);
        if (versionCode != null) versions.put(versionCode, targetFacts);
        Set<String> seenSubjects = new HashSet<>();
        for (InitialBalanceMainRow main : mainRows) {
            if (main == null || main.getYear() != year || !period.periodId().equals(main.getPeriodId())
                || main.getSubjectCode() == null || main.getSubjectCode().isBlank()
                || main.getVersionCode() == null || main.getVersionCode().isBlank()
                || main.getDebitAmount() == null || main.getCreditAmount() == null || main.getInitialDate() == null
                || main.getRemark() == null || main.getDebitAmount().signum() < 0 || main.getCreditAmount().signum() < 0
                || !period.startDate().equals(main.getInitialDate()) || !seenSubjects.add(main.getSubjectCode())) {
                throw new TenantLifecycleFenceException("期初主档事实无法核实");
            }
            int detailsIsNull = main.getDetailsIsNull() == null ? -1 : main.getDetailsIsNull();
            List<InitialBalanceDetailRecord> details = detailsBySubject.getOrDefault(main.getSubjectCode(), List.of());
            if ((detailsIsNull != 0 && detailsIsNull != 1) || (detailsIsNull == 1 && !details.isEmpty())) {
                throw new TenantLifecycleFenceException("期初辅助明细原值无法核实");
            }
            List<InitialBalanceDetailRecord> persistedDetails = detailsIsNull == 1 ? null : details;
            InitialBalanceRecord record = new InitialBalanceRecord(tenantCode, year, main.getVersionCode(),
                main.getPeriodId(), main.getSubjectCode(), main.getDebitAmount(), main.getCreditAmount(),
                main.getInitialDate(), main.getRemark(), persistedDetails, main.getBalanceDirection(), main.getAmountText(),
                combinationsBySubject.get(main.getSubjectCode()));
            VersionFacts sourceFacts = versions.computeIfAbsent(main.getVersionCode(), sourceFactsLoader);
            AccountingSubjectResponse sourceSubject = sourceFacts.subjects().get(main.getSubjectCode());
            AccountingSubjectResponse targetSubject = targets.get(main.getSubjectCode());
            requireCompatibleSubject(sourceSubject, targetSubject);
            if (record.combinations().isEmpty()) {
                validateStoredBalance(record, details);
                var targetRequirements = targetFacts.completeRequirements(targetSubject);
                requireCompatibleAuxiliaryDetails(sourceSubject, targetSubject, details, sourceFacts, targetFacts,
                    targetRequirements);
                validateBusinessRules(targetSubject, details, targetRules, targetRequirements, TenantLifecycleFenceException::new);
            } else {
                validateStoredCombinations(record);
            }
            records.put(main.getSubjectCode(), record);
        }
        for (String subjectCode : detailsBySubject.keySet()) {
            if (!records.containsKey(subjectCode)) throw new TenantLifecycleFenceException("期初孤立辅助明细无法核实");
        }
        List<InitialBalanceRowResponse> rows = mainRows.stream()
            .map(main -> businessRow(targets.get(main.getSubjectCode()), subjects,
                records.get(main.getSubjectCode()), records, sealed))
            .filter(value -> matches(value, category, keyword, auxiliaryStatus))
            .toList();
        BigDecimal rawDebitTotal = rows.stream().filter(InitialBalanceRowResponse::leaf)
            .map(row -> records.get(row.subjectCode()).debitAmount()).reduce(ZERO, BigDecimal::add);
        BigDecimal rawCreditTotal = rows.stream().filter(InitialBalanceRowResponse::leaf)
            .map(row -> records.get(row.subjectCode()).creditAmount()).reduce(ZERO, BigDecimal::add);
        BigDecimal difference = rawDebitTotal.subtract(rawCreditTotal).abs();
        return new BusinessBalanceRead(new InitialBalanceListResponse(tenantCode, year, period.periodCode(), sealed,
            trialed, rows, new InitialBalanceSummaryResponse(rawDebitTotal, rawCreditTotal, difference,
                difference.signum() == 0), bookkeeping), period, subjects, targets, records, state, Map.copyOf(versions));
    }

    private Map<String, List<InitialBalanceDetailRecord>> businessDetails(List<InitialBalanceDetailRow> rows,
        AccountingBusinessReadScope scope, EnabledAccountingPeriodResponse period, List<InitialBalanceMainRow> mainRows) {
        return businessDetails(rows, scope.getYear(), period.periodId(), mainRows);
    }

    private Map<String, List<InitialBalanceDetailRecord>> businessDetails(List<InitialBalanceDetailRow> rows,
        int year, String periodId, List<InitialBalanceMainRow> mainRows) {
        if (rows == null || mainRows == null) throw new TenantLifecycleFenceException("期初明细查询结果无法核实");
        Set<String> mainCodes = mainRows.stream().filter(Objects::nonNull).map(InitialBalanceMainRow::getSubjectCode)
            .collect(java.util.stream.Collectors.toSet());
        Map<String, List<InitialBalanceDetailRecord>> grouped = new HashMap<>();
        Map<String, Integer> lastOrdinal = new HashMap<>();
        for (InitialBalanceDetailRow row : rows) {
            if (row == null || row.getYear() != year || !periodId.equals(row.getPeriodId())
                || row.getSubjectCode() == null || !mainCodes.contains(row.getSubjectCode())
                || row.getDetailOrdinal() != lastOrdinal.getOrDefault(row.getSubjectCode(), 0) + 1
                || row.getDimCode() == null || row.getDimCode().isBlank()
                || row.getValueCode() == null || row.getValueCode().isBlank()
                || row.getDebitAmount() == null || row.getCreditAmount() == null
                || row.getDebitAmount().signum() < 0 || row.getCreditAmount().signum() < 0) {
                throw new TenantLifecycleFenceException("期初辅助明细事实无法核实");
            }
            lastOrdinal.put(row.getSubjectCode(), row.getDetailOrdinal());
            grouped.computeIfAbsent(row.getSubjectCode(), ignored -> new ArrayList<>()).add(
                new InitialBalanceDetailRecord(row.getDimCode(), row.getValueCode(), row.getDimensionName(),
                    row.getDimensionValue(), row.getDebitAmount(), row.getCreditAmount(), row.getRemark()));
        }
        return grouped;
    }

    private Map<String, AccountingSubjectResponse> indexSubjects(List<AccountingSubjectResponse> subjects) {
        if (subjects == null) throw new TenantLifecycleFenceException("科目版本事实无法核实");
        Map<String, AccountingSubjectResponse> indexed = new HashMap<>();
        for (AccountingSubjectResponse subject : subjects) {
            if (subject == null || subject.subjectCode() == null || subject.subjectCode().isBlank()
                || indexed.putIfAbsent(subject.subjectCode(), subject) != null) {
                throw new TenantLifecycleFenceException("科目版本身份无法核实");
            }
        }
        return indexed;
    }

    private Map<String, AccountingSubjectResponse> indexSubjects(List<AccountingSubjectResponse> subjects,
        String tenantCode, int year, String versionCode) {
        Map<String, AccountingSubjectResponse> indexed = indexSubjects(subjects);
        if (indexed.values().stream().anyMatch(subject -> !tenantCode.equals(subject.tenantCode())
            || subject.year() != year || !versionCode.equals(subject.versionCode()))) {
            throw new TenantLifecycleFenceException("科目版本归属无法核实");
        }
        return indexed;
    }

    private void requireCompatibleSubject(AccountingSubjectResponse source, AccountingSubjectResponse target) {
        requireCompatibleSubject(source, target, true);
    }

    private void requireCompatibleSubject(AccountingSubjectResponse source, AccountingSubjectResponse target,
        boolean requireEnabled) {
        if (source == null || target == null || !Objects.equals(source.subjectCode(), target.subjectCode())
            || !Objects.equals(source.parentCode(), target.parentCode()) || source.level() != target.level()
            || !Objects.equals(source.direction(), target.direction()) || !Objects.equals(source.category(), target.category())
            || source.leaf() != target.leaf() || requireEnabled && !target.enabled() || !target.leaf()) {
            throw new TenantLifecycleFenceException("期初来源科目与年度目标科目不兼容");
        }
    }

    private Map<String, List<InitialBalanceCombination>> combinationFacts(List<InitialBalanceCombination.Row> rows,
        List<InitialBalanceMainRow> mains) {
        if (rows == null) throw invalidStoredCombination();
        Set<String> subjects = new HashSet<>();
        for (var main : mains) if (main != null) subjects.add(main.getSubjectCode());
        Map<String, Map<String, List<InitialBalanceCombination.Row>>> bySubject = new LinkedHashMap<>();
        for (var row : rows) {
            if (row == null || row.getSubjectCode() == null || !subjects.contains(row.getSubjectCode())
                || row.getCombinationKey() == null || row.getCombinationOrdinal() == null) throw invalidStoredCombination();
            bySubject.computeIfAbsent(row.getSubjectCode(), ignored -> new LinkedHashMap<>())
                .computeIfAbsent(row.getCombinationKey(), ignored -> new ArrayList<>()).add(row);
        }
        Map<String, List<InitialBalanceCombination>> result = new HashMap<>();
        bySubject.forEach((subject, groups) -> {
            List<InitialBalanceCombination> combinations = new ArrayList<>();
            for (var group : groups.values()) combinations.add(readCombination(group, combinations.size() + 1));
            result.put(subject, List.copyOf(combinations));
        });
        return result;
    }

    private InitialBalanceCombination readCombination(List<InitialBalanceCombination.Row> rows, int ordinal) {
        var first = rows.getFirst();
        if (first.getCombinationOrdinal() != ordinal || first.getAmount() == null || first.getAmountText() == null) {
            throw invalidStoredCombination();
        }
        BigDecimal exactAmount;
        try {
            exactAmount = combinationAmount(first.getAmountText());
        } catch (IllegalArgumentException | BusinessException invalid) {
            throw invalidStoredCombination();
        }
        if (exactAmount.compareTo(first.getAmount()) != 0) throw invalidStoredCombination();
        List<InitialBalanceCombination.Item> items = new ArrayList<>();
        Map<String, String> identities = new HashMap<>();
        for (var row : rows) {
            if (row.getCombinationOrdinal() != ordinal || row.getAmount() == null || row.getAmount().compareTo(exactAmount) != 0
                || !first.getAmountText().equals(row.getAmountText())) throw invalidStoredCombination();
            if (row.getDimensionOrdinal() == null) {
                if (rows.size() != 1 || row.getDimTypeId() != null || row.getValueId() != null || row.getDimName() != null
                    || row.getValueCode() != null || row.getValueName() != null) throw invalidStoredCombination();
                continue;
            }
            if (row.getDimensionOrdinal() != items.size() + 1 || row.getDimTypeId() == null || row.getDimTypeId().isBlank()
                || row.getValueId() == null || row.getValueId() <= 0 || row.getValueCode() == null || row.getValueCode().isBlank()
                || row.getDimName() == null || row.getValueName() == null) throw invalidStoredCombination();
            String valueId = Long.toString(row.getValueId());
            if (identities.putIfAbsent(row.getDimTypeId(), valueId) != null) throw invalidStoredCombination();
            items.add(new InitialBalanceCombination.Item(row.getDimTypeId(), valueId, row.getDimName(),
                row.getValueCode(), row.getValueName()));
        }
        if (!first.getCombinationKey().equals(AuxiliaryService.voucherCombinationKey(identities))) throw invalidStoredCombination();
        return new InitialBalanceCombination(first.getCombinationKey(), exactAmount, first.getAmountText(), items);
    }

    private void validateStoredCombinations(InitialBalanceRecord record) {
        if (record.combinations().isEmpty()) return;
        if (record.details() != null && !record.details().isEmpty() || record.balanceDirection() == null
            || record.debitAmount() == null || record.creditAmount() == null) throw invalidStoredCombination();
        String direction = storedBalanceDirection(record);
        BigDecimal expected = "借".equals(direction) ? record.debitAmount() : record.creditAmount();
        if (combinationTotal(record.combinations()).compareTo(expected) != 0) throw invalidStoredCombination();
    }

    private TenantLifecycleFenceException invalidStoredCombination() {
        return new TenantLifecycleFenceException("期初辅助组合的来源或金额无法核实");
    }

    private BigDecimal combinationTotal(List<InitialBalanceCombination> combinations) {
        return combinations.stream().map(InitialBalanceCombination::amount).reduce(ZERO, BigDecimal::add);
    }

    private BigDecimal combinationAmount(String text) {
        if (text == null || !text.strip().matches("-?[0-9]+(?:\\.[0-9]+)?")) {
            throw new IllegalArgumentException("请输入十进制期初组合金额");
        }
        return balanceAmount(new BigDecimal(text.strip()), 2203);
    }

    /** 迁移累计沿期初的同版规则处理完整组合，避免对同一科目维护两套辅助维度口径。 */
    Map<String, Boolean> migrationSupplementRequirements(AccountingBusinessReadScope scope, AccountingSubjectResponse subject,
        List<AccountingSubjectResponse> versionSubjects) {
        var facts = new VersionFacts(indexSubjects(versionSubjects, scope.getTenantCode(), scope.getYear(), subject.versionCode()),
            auxiliaryService.rules(scope, subject.versionCode()));
        return combinationRequirements(subject, facts, facts.completeRequirements(subject));
    }

    record MigrationTransferBalance(String periodId, String versionCode, String stableSubjectId, String subjectCode,
        LocalDate asOf, String direction, BigDecimal amount, Map<String, String> combination) { }

    /** 只取首次转入日的实际期初记录。辅助分项必须命中整个组合，不能沿用科目总额。 */
    MigrationTransferBalance resolveMigrationTransferBalance(AccountingBusinessReadScope scope,
        AccountingPeriodService.InitialBalanceAnchor anchor, String stableSubjectId, String versionCode,
        Map<String, String> combination) {
        var period = anchor.period();
        if (!"BALANCE_MIGRATION".equals(anchor.bookkeeping().migrationMode()) || !period.tenantCode().equals(scope.getTenantCode())
            || !period.periodCode().equals(anchor.bookkeeping().bookStartPeriod()) || period.year() != scope.getYear()
            || !scope.getVersionCode().equals(versionCode)) throw missingTransferBalance();
        var subjects = subjectService.findBusinessSubjects(scope).stream()
            .filter(subject -> stableSubjectId.equals(subject.stableSubjectId())).toList();
        if (subjects.size() != 1) throw missingTransferBalance();
        var subject = subjects.getFirst();
        if (!subject.enabled() || !subject.leaf() || !scope.getTenantCode().equals(subject.tenantCode())
            || scope.getYear() != subject.year() || !versionCode.equals(subject.versionCode())) throw missingTransferBalance();
        var main = businessMapper.findBusinessRecord(scope, period.periodId(), subject.subjectCode());
        if (main == null || main.getYear() != scope.getYear() || !versionCode.equals(main.getVersionCode())
            || !period.periodId().equals(main.getPeriodId()) || !subject.subjectCode().equals(main.getSubjectCode())
            || !period.startDate().equals(main.getInitialDate()) || main.getDebitAmount() == null || main.getCreditAmount() == null
            || main.getDebitAmount().signum() < 0 || main.getCreditAmount().signum() < 0) throw missingTransferBalance();
        String direction = storedBalanceDirection(main.getBalanceDirection(), main.getDebitAmount(), main.getCreditAmount());
        if (direction == null) throw missingTransferBalance();
        boolean debit = "借".equals(direction);
        BigDecimal amount = debit ? main.getDebitAmount() : main.getCreditAmount();
        if (!combination.isEmpty()) {
            var rows = businessMapper.findCombinations(scope, period.periodId());
            if (rows == null) throw missingTransferBalance();
            var subjectRows = rows.stream().filter(row -> row != null && subject.subjectCode().equals(row.getSubjectCode())).toList();
            var persisted = combinationFacts(subjectRows, List.of(main)).getOrDefault(subject.subjectCode(), List.of());
            if (combinationTotal(persisted).compareTo(amount) != 0) throw missingTransferBalance();
            var matches = persisted.stream().filter(candidate -> candidate.items().size() == combination.size()
                && candidate.items().stream().allMatch(item -> item.valueId().equals(combination.get(item.dimTypeId())))).toList();
            if (matches.size() != 1) throw missingTransferBalance();
            amount = matches.getFirst().amount();
        }
        scope.checkCurrentAction();
        return new MigrationTransferBalance(period.periodId(), versionCode, stableSubjectId, subject.subjectCode(),
            period.startDate(), debit ? "DEBIT" : "CREDIT", amount, Map.copyOf(combination));
    }

    private static BusinessException missingTransferBalance() {
        return new BusinessException(2202, "未取得同一转入期间、科目版本及对象的实际期初余额", HttpStatus.CONFLICT);
    }

    private Map<String, Boolean> combinationRequirements(AccountingSubjectResponse subject,
        VersionFacts facts, Optional<Map<String, Dimension>> complete) {
        if (complete.isPresent()) {
            Map<String, Boolean> requirements = new LinkedHashMap<>();
            complete.get().forEach((code, dimension) -> requirements.put(code, dimension.required()));
            return requirements;
        }
        var subjects = facts.subjects();
        Map<String, Integer> ancestry = new LinkedHashMap<>();
        for (var current = subject; current != null;) {
            if (ancestry.putIfAbsent(current.subjectCode(), ancestry.size()) != null) {
                throw new TenantLifecycleFenceException("期初辅助规则的科目父链无法核实");
            }
            String parent = current.parentCode();
            if (parent == null || parent.isBlank()) break;
            current = subjects.get(parent);
            if (current == null) throw new TenantLifecycleFenceException("期初辅助规则的科目父链不完整");
        }
        Map<String, Integer> effectiveRanks = new HashMap<>();
        Map<String, Boolean> requirements = new LinkedHashMap<>();
        Map<String, Set<Integer>> applied = new HashMap<>();
        for (var rule : facts.rules()) {
            if (!"启用".equals(rule.status()) || !rule.applicableBusinesses().contains("期初")) continue;
            String scope = rule.subjectScope().strip();
            Integer rank = ancestry.get(scope);
            if (rank == null && !subjects.containsKey(scope)) {
                var matchingNames = subjects.values().stream().filter(item -> scope.equals(item.subjectName())).toList();
                boolean category = scope.equals(subject.category());
                boolean ancestorName = matchingNames.stream().anyMatch(item -> ancestry.containsKey(item.subjectCode()));
                if (ancestorName && (category || matchingNames.size() != 1)) {
                    throw new TenantLifecycleFenceException("期初辅助规则的科目范围有歧义");
                }
                if (ancestorName) rank = ancestry.get(matchingNames.getFirst().subjectCode());
                else if (category) rank = ancestry.size();
            }
            if (rank == null) continue;
            if (!"必填".equals(rule.required()) && !"选填".equals(rule.required()) || rule.dimTypes().isEmpty()) {
                throw new TenantLifecycleFenceException("期初辅助规则的填写要求或维度无法核实");
            }
            for (String dimension : rule.dimTypes()) {
                if (!applied.computeIfAbsent(dimension, ignored -> new HashSet<>()).add(rank)) {
                    throw new IllegalArgumentException("同一范围存在重复的期初辅助规则：" + dimension);
                }
                if (rank < effectiveRanks.getOrDefault(dimension, Integer.MAX_VALUE)) {
                    effectiveRanks.put(dimension, rank);
                    requirements.put(dimension, "必填".equals(rule.required()));
                }
            }
        }
        return requirements;
    }

    private List<InitialBalanceCombination> resolveCombinations(List<InitialBalanceCombination.Input> inputs,
        AccountingBusinessReadScope scope, Map<String, Boolean> requirements) {
        List<InitialBalanceCombination> combinations = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        for (var input : inputs) {
            if (input == null || input.items() == null) throw new IllegalArgumentException("请选择完整的期初辅助组合");
            BigDecimal amount = combinationAmount(input.amount());
            Map<String, String> selected = new HashMap<>();
            List<InitialBalanceCombination.Item> items = new ArrayList<>();
            for (var item : input.items()) {
                if (item == null || !requirements.containsKey(item.dimTypeId()) || item.valueId() == null
                    || !item.valueId().matches("[1-9][0-9]{0,18}")) {
                    throw new IllegalArgumentException("期初辅助组合含不适用或无效的维度值");
                }
                long valueId;
                try {
                    valueId = Long.parseLong(item.valueId());
                } catch (NumberFormatException invalid) {
                    throw new IllegalArgumentException("期初辅助值ID无效");
                }
                if (selected.putIfAbsent(item.dimTypeId(), item.valueId()) != null) {
                    throw new IllegalArgumentException("期初辅助组合中每个维度只能选择一个值");
                }
                var dimension = auxiliaryService.findBusinessDimension(scope, item.dimTypeId())
                    .filter(AuxiliaryService.BusinessDimension::enabled)
                    .orElseThrow(() -> new IllegalArgumentException("期初辅助维度不存在或已停用"));
                var value = auxiliaryService.findSelectableBusinessValueById(scope, dimension.dimCode(), valueId)
                    .orElseThrow(() -> new IllegalArgumentException("期初辅助值不存在或已停用"));
                items.add(new InitialBalanceCombination.Item(dimension.dimCode(), value.valueId(), dimension.displayName(),
                    value.valueCode(), value.valueName()));
            }
            String key = AuxiliaryService.voucherCombinationKey(selected);
            if (!keys.add(key)) throw new IllegalArgumentException("同一科目不能保存重复的期初辅助组合");
            combinations.add(new InitialBalanceCombination(key, amount, input.amount(), items));
        }
        return List.copyOf(combinations);
    }

    private void validateCombinationDimensions(List<InitialBalanceCombination> combinations, Map<String, Boolean> requirements) {
        if (combinations.isEmpty() && requirements.containsValue(true)) {
            throw new BusinessException(2206, "该科目必须填写期初辅助组合", HttpStatus.BAD_REQUEST);
        }
        for (var combination : combinations) {
            Set<String> selected = new HashSet<>();
            for (var item : combination.items()) {
                if (!requirements.containsKey(item.dimTypeId()) || !selected.add(item.dimTypeId())) {
                    throw new IllegalArgumentException("期初辅助组合含不适用或重复的维度");
                }
            }
            for (var requirement : requirements.entrySet()) {
                if (requirement.getValue() && !selected.contains(requirement.getKey())) {
                    throw new BusinessException(2207, "缺少必填辅助核算维度：" + requirement.getKey(), HttpStatus.BAD_REQUEST);
                }
            }
        }
    }

    private void validateStoredBalance(InitialBalanceRecord record, List<InitialBalanceDetailRecord> details) {
        if (details != null && !details.isEmpty()) {
            BigDecimal debit = details.stream().map(InitialBalanceDetailRecord::debitAmount).reduce(ZERO, BigDecimal::add);
            BigDecimal credit = details.stream().map(InitialBalanceDetailRecord::creditAmount).reduce(ZERO, BigDecimal::add);
            if (debit.compareTo(record.debitAmount()) != 0 || credit.compareTo(record.creditAmount()) != 0) {
                throw new TenantLifecycleFenceException("期初辅助明细金额与主档不一致");
            }
        }
    }

    private void requireCompatibleAuxiliaryDetails(AccountingSubjectResponse sourceSubject,
        AccountingSubjectResponse targetSubject, List<InitialBalanceDetailRecord> details,
        VersionFacts sourceFacts, VersionFacts targetFacts, Optional<Map<String, Dimension>> targetRequirements) {
        if (details == null || details.isEmpty()) return;
        var sourceRequirements = sourceFacts == targetFacts ? targetRequirements : sourceFacts.completeRequirements(sourceSubject);
        requireCompatibleRuleSubject(sourceSubject, targetSubject, sourceRequirements, targetRequirements);
        Set<String> targetDimensions = targetRequirements.map(Map::keySet)
            .orElseGet(() -> applicableAuxiliaryDimensions(targetSubject, targetFacts.rules()));
        Set<String> sourceDimensions = sourceFacts == targetFacts ? targetDimensions : sourceRequirements.map(Map::keySet)
            .orElseGet(() -> applicableAuxiliaryDimensions(sourceSubject, sourceFacts.rules()));
        if (details.stream().anyMatch(detail -> !sourceDimensions.contains(detail.dimCode())
            || !targetDimensions.contains(detail.dimCode()))) {
            throw new TenantLifecycleFenceException("期初辅助明细维度不受来源版与年度目标版规则共同支持");
        }
    }

    private void requireCompatibleRuleSubject(AccountingSubjectResponse source, AccountingSubjectResponse target,
        Optional<Map<String, Dimension>> sourceRequirements, Optional<Map<String, Dimension>> targetRequirements) {
        if ((sourceRequirements.isPresent() || targetRequirements.isPresent()) && (target.stableSubjectId() == null
            || !target.stableSubjectId().equals(source.stableSubjectId()))) {
            throw new TenantLifecycleFenceException("期初来源与目标科目的稳定身份无法核实");
        }
    }

    private Set<String> applicableAuxiliaryDimensions(AccountingSubjectResponse subject,
        List<AuxiliaryService.BusinessRule> rules) {
        Set<String> dimensions = new HashSet<>();
        for (AuxiliaryService.BusinessRule rule : rules) {
            if ("启用".equals(rule.status()) && rule.applicableBusinesses().contains("期初")
                && matchesSubjectScope(rule.subjectScope(), subject)) {
                dimensions.addAll(rule.dimTypes());
            }
        }
        return dimensions;
    }

    private void validateBusinessRules(AccountingSubjectResponse subject, List<InitialBalanceDetailRecord> details,
        List<AuxiliaryService.BusinessRule> rules, Optional<Map<String, Dimension>> complete,
        Function<String, RuntimeException> invalidDetails) {
        List<InitialBalanceDetailRecord> actualDetails = details == null ? List.of() : details;
        if (complete.isPresent()) {
            validateCompleteDetails(actualDetails, complete.get(), invalidDetails);
            return;
        }
        for (AuxiliaryService.BusinessRule rule : rules) {
            if (!"启用".equals(rule.status()) || !rule.applicableBusinesses().contains("期初")
                || !matchesSubjectScope(rule.subjectScope(), subject)) continue;
            if (!"必填".equals(rule.required()) && !"选填".equals(rule.required())) {
                throw new TenantLifecycleFenceException("期初辅助规则required_code无法核实");
            }
            if ("必填".equals(rule.required()) && rule.dimTypes().isEmpty()) {
                throw new TenantLifecycleFenceException("期初必填辅助规则无法核实");
            }
            for (String dimCode : rule.dimTypes()) {
                long count = actualDetails.stream().filter(detail -> dimCode.equals(detail.dimCode())).count();
                if ("必填".equals(rule.required()) && count == 0) {
                    throw new TenantLifecycleFenceException("既有期初事实不满足辅助核算规则");
                }
                if (!rule.allowMulti() && count > 1) {
                    throw new TenantLifecycleFenceException("既有期初事实不满足辅助核算多选规则");
                }
            }
        }
    }

    private void validateCompleteDetails(List<InitialBalanceDetailRecord> details, Map<String, Dimension> requirements,
        Function<String, RuntimeException> invalidDetails) {
        Map<String, Set<String>> values = new HashMap<>();
        for (var detail : details) {
            if (!requirements.containsKey(detail.dimCode()) || detail.valueCode() == null || detail.valueCode().isBlank()) {
                throw invalidDetails.apply("期初明细维度或值不受已核规则支持");
            }
            values.computeIfAbsent(detail.dimCode(), ignored -> new HashSet<>()).add(detail.valueCode());
        }
        for (var dimension : requirements.values()) {
            int count = values.getOrDefault(dimension.dimTypeId(), Set.of()).size();
            if (dimension.required() && count == 0 || !dimension.multiValue() && count > 1) {
                throw invalidDetails.apply("期初辅助明细不满足维度填写要求：" + dimension.dimTypeId());
            }
        }
    }

    private InitialBalanceRowResponse businessRow(AccountingSubjectResponse subject,
        List<AccountingSubjectResponse> subjects, InitialBalanceRecord stored,
        Map<String, InitialBalanceRecord> records, boolean sealed) {
        if (subject == null) throw new TenantLifecycleFenceException("期初科目目标无法核实");
        BigDecimal debit = stored == null ? ZERO : stored.debitAmount();
        BigDecimal credit = stored == null ? ZERO : stored.creditAmount();
        List<InitialBalanceDetailResponse> details = stored == null || stored.details() == null ? List.of()
            : stored.details().stream().map(InitialBalanceDetailRecord::toResponse).toList();
        var combinations = stored == null ? List.<InitialBalanceCombination>of() : stored.combinations();
        if (!subject.leaf()) {
            List<AccountingSubjectResponse> leaves = descendants(subject, subjects);
            debit = leaves.stream().map(item -> Optional.ofNullable(records.get(item.subjectCode()))
                .map(InitialBalanceRecord::debitAmount).orElse(ZERO)).reduce(ZERO, BigDecimal::add);
            credit = leaves.stream().map(item -> Optional.ofNullable(records.get(item.subjectCode()))
                .map(InitialBalanceRecord::creditAmount).orElse(ZERO)).reduce(ZERO, BigDecimal::add);
        }
        return new InitialBalanceRowResponse(subject.tenantCode(), subject.year(), subject.subjectCode(),
            subject.subjectName(), subject.parentCode(), subject.category(), subject.direction(), subject.level(),
            subject.enabled(), subject.leaf(), subject.leaf() && subject.enabled() && !sealed,
            debit, credit,
            details.isEmpty() && combinations.isEmpty() ? "无" : "已拆分", stored == null ? null : stored.initialDate(),
            stored == null ? "" : stored.remark(), details,
            stored == null ? normalizedDirection(subject.direction()) : storedBalanceDirection(stored), combinations);
    }

    private void requireTenant(AccountingBusinessReadScope scope, String tenantCode) {
        if (scope == null || tenantCode == null || !tenantCode.equals(scope.getTenantCode())) {
            throw new TenantLifecycleFenceException("期初请求企业与可信路由不一致");
        }
    }

    private void requireBusinessDependencies() {
        if (routes == null || businessMapper == null || businessAuditWriter == null) {
            throw new TenantLifecycleFenceException("期初受控路由依赖未就绪");
        }
    }

    private <T> T executeLegacyWrite(java.util.function.Supplier<T> action) {
        return TransactionSynchronizationManager.isActualTransactionActive()
            ? action.get() : businessWriteTransaction.execute(status -> action.get());
    }

    private <T> T executeBusinessWrite(String tenantCode, int year, AccountingBusinessAction action,
        String actionType, String targetType, String targetCode, String changeSummary,
        Function<BusinessWriteContext, T> operation) {
        return executeBalanceTransaction(failureIntent -> executeBusinessWriteInCurrentTransaction(
            tenantCode, year, action, actionType, targetType, targetCode, changeSummary, operation, failureIntent));
    }

    private <T> T executeBalanceTransaction(Function<AtomicReference<TenantBusinessAuditWriter.FailureIntent>, T> operation) {
        requireBusinessDependencies();
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new TenantLifecycleFenceException("期初受控写入必须由独立服务事务发起");
        }
        AtomicReference<TenantBusinessAuditWriter.FailureIntent> failureIntent = new AtomicReference<>();
        try {
            return businessWriteTransaction.execute(status -> operation.apply(failureIntent));
        } catch (RuntimeException | Error failure) {
            appendFailureAfterRollback(failureIntent.get(), failure);
            throw failure;
        }
    }

    private <T> T executeBusinessWriteInCurrentTransaction(String tenantCode, int year,
        AccountingBusinessAction action, String actionType, String targetType, String targetCode,
        String changeSummary, Function<BusinessWriteContext, T> operation,
        AtomicReference<TenantBusinessAuditWriter.FailureIntent> failureIntent) {
        BusinessWriteRoute route = routes.currentExclusiveWrite();
        BusinessWriteContext context = new BusinessWriteContext(tenantCode, year, route,
            new TenantBusinessAuditWriter.ActionFacts("INITIAL_BALANCE", actionType, targetType,
                targetCode, changeSummary));
        boolean lockHeldBefore = hasTenantYearLock(tenantCode, year);
        boolean scopesClosed = false;
        Throwable primaryFailure = null;
        try {
            TrustedBusinessYearContext trustedYear = routes.resolveAccountingBusinessYear(route, action, year);
            context.trustedYear = trustedYear;
            context.readScope = routes.currentAccountingBusinessRead(route, action, trustedYear);
            if (action == AccountingBusinessAction.BALANCE_TRIAL) {
                context.trialScope = routes.currentInitialBalanceTrial(route, trustedYear);
            } else {
                context.writeScope = routes.currentAccountingBusinessWrite(route, action, trustedYear);
            }
            acquireTenantYearLock(tenantCode, year);
            requireTenant(context.readScope, tenantCode);
            context.readScope.checkCurrentAction();
            if (context.writeScope != null) context.writeScope.checkCurrentAction();
            if (context.trialScope != null) context.trialScope.checkCurrentAction();
            context.actionEstablished = true;
            T result = operation.apply(context);
            if (!context.noChange && (action == AccountingBusinessAction.BALANCE_MANAGE
                || action == AccountingBusinessAction.BALANCE_IMPORT)) {
                advanceFirstMigrationDraft(context);
            }
            closeBusinessScopes(context);
            scopesClosed = true;
            if (context.noChange) return result;
            if (context.audit == null || context.beforeSnapshot == null || context.afterSnapshot == null) {
                throw new TenantLifecycleFenceException("期初审计快照未完整生成");
            }
            context.audit.appendSuccess(context.beforeSnapshot, context.afterSnapshot);
            return result;
        } catch (RuntimeException | Error failure) {
            primaryFailure = failure;
            try {
                var audit = context.startAudit();
                if (audit != null) failureIntent.set(audit.toFailureIntent(context.failureFacts(failure)));
            } catch (RuntimeException | Error auditFailure) {
                if (auditFailure != failure) failure.addSuppressed(auditFailure);
            }
            throw failure;
        } finally {
            if (!scopesClosed) {
                try {
                    closeBusinessScopes(context);
                } catch (RuntimeException | Error closeFailure) {
                    if (primaryFailure == null) throw closeFailure;
                    if (closeFailure != primaryFailure) primaryFailure.addSuppressed(closeFailure);
                }
            }
            if (!lockHeldBefore) markTenantYearLockReleaseReady(tenantCode, year);
        }
    }

    private void advanceFirstMigrationDraft(BusinessWriteContext context) {
        var bookkeeping = context.bookkeeping;
        var period = context.period;
        if (bookkeeping == null || period == null) throw invalidBusinessWrite();
        if (!"BALANCE_MIGRATION".equals(bookkeeping.migrationMode())
            || !bookkeeping.bookStartPeriod().equals(period.periodCode())) return;
        if (context.audit == null || !period.adjustable() || period.year() != context.year
            || !context.tenantCode.equals(period.tenantCode())) throw invalidBusinessWrite();

        int fiscalYear = bookkeeping.bookStartFiscalYear();
        var scope = context.writeScope;
        var basis = firstMigrationBasis(auditJson, bookkeeping, period, context.trustedYear);

        var current = firstMigrationRow(scope, fiscalYear);
        long migrationId;
        long revision;
        if (current == null || current.migrationId() == null) {
            if (current != null && (current.revision() != null || current.state() != null || current.basisJson() != null)) {
                throw invalidBusinessWrite();
            }
            migrationId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
            revision = 1L;
            if (businessMapper.createFirstMigration(scope, fiscalYear, migrationId, basis.toString(), current != null) != 1) {
                throw invalidBusinessWrite();
            }
        } else {
            migrationId = current.migrationId();
            if (migrationId <= 0 || current.revision() == null || current.revision() <= 0
                || current.revision() == Long.MAX_VALUE || !sameFirstMigrationBasis(current.basisJson(), basis)) {
                throw invalidBusinessWrite();
            }
            if (!"DRAFT".equals(current.state())) {
                throw new BusinessException(2202, "首次迁移草稿当前不可修改", HttpStatus.CONFLICT);
            }
            revision = current.revision() + 1;
            if (businessMapper.advanceFirstMigration(scope, current) != 1) throw invalidBusinessWrite();
        }

        var written = firstMigrationRow(scope, fiscalYear);
        if (written == null || !Long.valueOf(migrationId).equals(written.migrationId())
            || !Long.valueOf(revision).equals(written.revision()) || !"DRAFT".equals(written.state())
            || !sameFirstMigrationBasis(written.basisJson(), basis)) throw invalidBusinessWrite();
    }

    static JsonNode firstMigrationBasis(ObjectMapper json, AccountingPeriodService.InitialBalanceBookkeeping bookkeeping,
        EnabledAccountingPeriodResponse period, TrustedBusinessYearContext year) {
        return json.createObjectNode()
            .put("formatVersion", 1)
            .put("migrationMode", bookkeeping.migrationMode())
            .put("accountingStandard", bookkeeping.accountingStandard().name())
            .put("bookStartFiscalYear", bookkeeping.bookStartFiscalYear())
            .put("bookStartPeriod", period.periodCode())
            .put("bookStartPeriodId", period.periodId())
            .put("subjectYear", year.getYear())
            .put("subjectVersionRef", year.getVersionCode());
    }

    private InitialBalanceFirstMigrationRow firstMigrationRow(AccountingBusinessWriteScope scope, int fiscalYear) {
        return lockFirstMigration(businessMapper, scope, fiscalYear);
    }

    static InitialBalanceFirstMigrationRow lockFirstMigration(InitialBalanceMapper mapper,
        AccountingBusinessWriteScope scope, int fiscalYear) {
        var current = mapper.lockFirstMigration(scope, fiscalYear);
        if (current == null || current.size() > 1) throw invalidBusinessWrite();
        if (current.isEmpty()) return null;
        var row = current.getFirst();
        if (row == null || row.year() != fiscalYear) throw invalidBusinessWrite();
        return row;
    }

    private boolean sameFirstMigrationBasis(String stored, JsonNode expected) {
        if (stored == null) return false;
        try {
            return expected.equals(auditJson.readTree(stored));
        } catch (JsonProcessingException invalid) {
            return false;
        }
    }

    private void closeBusinessScopes(BusinessWriteContext context) {
        Throwable firstFailure = null;
        if (context.trialScope != null) {
            try { context.trialScope.close(); } catch (RuntimeException | Error failure) { firstFailure = failure; }
            context.trialScope = null;
        }
        if (context.writeScope != null) {
            try { context.writeScope.close(); }
            catch (RuntimeException | Error failure) {
                if (firstFailure == null) firstFailure = failure;
                else if (failure != firstFailure) firstFailure.addSuppressed(failure);
            }
            context.writeScope = null;
        }
        if (context.readScope != null) {
            try { context.readScope.close(); }
            catch (RuntimeException | Error failure) {
                if (firstFailure == null) firstFailure = failure;
                else if (failure != firstFailure) firstFailure.addSuppressed(failure);
            }
            context.readScope = null;
        }
        if (firstFailure instanceof RuntimeException runtime) throw runtime;
        if (firstFailure instanceof Error error) throw error;
    }

    private void appendFailureAfterRollback(TenantBusinessAuditWriter.FailureIntent intent, Throwable originalFailure) {
        if (intent == null) return;
        try {
            businessAuditWriter.appendFailureAfterRollback(intent);
        } catch (RuntimeException | Error auditFailure) {
            if (auditFailure != originalFailure) originalFailure.addSuppressed(auditFailure);
        }
    }

    private TenantBusinessAuditWriter.SafeFailureCode safeFailureCode(Throwable failure, boolean actionEstablished) {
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
        return failure instanceof TenantLifecycleFenceException
            ? actionEstablished ? TenantBusinessAuditWriter.InternalFailureCategory.STATE_INTEGRITY_REJECTED
                : TenantBusinessAuditWriter.InternalFailureCategory.TRUSTED_ROUTE_OR_PERMISSION_REJECTED
            : TenantBusinessAuditWriter.InternalFailureCategory.STATE_INTEGRITY_REJECTED;
    }

    private TenantBusinessAuditWriter.NullableFlagValue nullableFlag(Integer value) {
        if (value == null) return TenantBusinessAuditWriter.NullableFlagValue.SQL_NULL;
        return value == 0 ? TenantBusinessAuditWriter.NullableFlagValue.ZERO
            : value == 1 ? TenantBusinessAuditWriter.NullableFlagValue.ONE
            : TenantBusinessAuditWriter.NullableFlagValue.INVALID;
    }

    private String balanceAuditTarget(int year, String periodId, String subjectCode) {
        return year + ":" + (subjectCode == null ? "*" : subjectCode);
    }

    private String auditJson(Object value) {
        try {
            return auditJson.writeValueAsString(value);
        } catch (JsonProcessingException invalid) {
            throw new TenantLifecycleFenceException("期初审计事实无法编码");
        }
    }

    private String balanceSetSnapshot(BusinessBalanceRead read) {
        List<BalanceAuditRecord> records = read.records().values().stream()
            .sorted(java.util.Comparator.comparing(InitialBalanceRecord::subjectCode))
            .map(BalanceAuditRecord::from).toList();
        InitialBalanceYearStateRow state = read.state();
        return auditJson(new BalanceSetAuditSnapshot(read.response().tenantCode(), read.response().year(),
            read.period().periodId(), records, state == null ? null : state.getSealed(),
            state == null ? null : state.getBalanced()));
    }

    private String balanceObjectSnapshot(BusinessBalanceRead read, String subjectCode) {
        InitialBalanceRecord record = read.records().get(subjectCode);
        return auditJson(new BalanceObjectAuditSnapshot(read.response().tenantCode(), read.response().year(),
            read.period().periodId(), subjectCode, record == null ? null : BalanceAuditRecord.from(record),
            read.state() == null ? null : read.state().getSealed(),
            read.state() == null ? null : read.state().getBalanced()));
    }

    private String balanceSetSnapshot(String tenantCode, int year, EnabledAccountingPeriodResponse period,
        Map<String, InitialBalanceRecord> records, InitialBalanceYearStateRow state) {
        List<BalanceAuditRecord> rows = records.values().stream().sorted(java.util.Comparator.comparing(InitialBalanceRecord::subjectCode))
            .map(BalanceAuditRecord::from).toList();
        return auditJson(new BalanceSetAuditSnapshot(tenantCode, year, period.periodId(), rows,
            state == null ? null : state.getSealed(), state == null ? null : state.getBalanced()));
    }

    private String stateSnapshot(String tenantCode, int year, InitialBalanceYearStateRow state) {
        return auditJson(new BalanceStateAuditSnapshot(tenantCode, year,
            state == null ? null : state.getSealed(), state == null ? null : state.getBalanced()));
    }

    private InitialBalanceRowResponse saveBusiness(BusinessWriteContext context, String subjectCode,
        InitialBalanceSaveRequest request, String importedDirection) {
        context.subjectCode = subjectCode;
        BusinessBalanceRead before = projectBusinessBalances(context.readScope, null, null, null, context);
        context.capture(before);
        InitialBalanceRecord existing = before.records().get(subjectCode);
        context.originalRecord = existing;
        context.proposedFlags(TenantBusinessAuditWriter.FlagAssignment.PRESERVE,
            TenantBusinessAuditWriter.FlagAssignment.SET_NULL);
        ensureEditableBusiness(before);
        AccountingSubjectResponse subject = before.targets().get(subjectCode);
        if (subject == null) throw new BusinessException(2004, "科目不存在", HttpStatus.NOT_FOUND);
        validateSubject(subject);
        VersionFacts target = before.versions().get(subject.versionCode());
        VersionFacts source = existing == null ? target : before.versions().get(existing.versionCode());
        if (source == null || target == null) throw new TenantLifecycleFenceException("期初科目版本无法核实");
        AccountingSubjectResponse sourceSubject = source.subjects().get(subjectCode);
        if (sourceSubject == null) throw new TenantLifecycleFenceException("期初来源科目无法核实");
        var targetRequirements = target.completeRequirements(subject);
        var sourceRequirements = source == target ? targetRequirements : source.completeRequirements(sourceSubject);
        requireCompatibleRuleSubject(sourceSubject, subject, sourceRequirements, targetRequirements);
        var combinations = existing == null ? List.<InitialBalanceCombination>of() : existing.combinations();
        if (request.combinations() != null) {
            if (request.details() != null && !request.details().isEmpty()) {
                throw new IllegalArgumentException("期初辅助组合和旧辅助明细须分别维护");
            }
            var requirements = combinationRequirements(subject, target, targetRequirements);
            combinations = resolveCombinations(request.combinations(), context.readScope, requirements);
            validateCombinationDimensions(combinations, requirements);
            if (combinations.isEmpty() && existing != null && existing.details() != null && !existing.details().isEmpty()) {
                throw new IllegalArgumentException("当前保存会清除既有辅助分配，请填写完整组合");
            }
        } else if (!combinations.isEmpty() && request.details() != null && !request.details().isEmpty()) {
            throw new IllegalArgumentException("已按完整组合保存，请在期初辅助组合中维护");
        } else if (!combinations.isEmpty() && (targetRequirements.isPresent() || sourceRequirements.isPresent())) {
            validateCombinationDimensions(combinations, combinationRequirements(subject, target, targetRequirements));
        }
        OpeningAmount openingAmount = openingAmountForSave(subject, existing, request, importedDirection, combinations);
        BigDecimal debitAmount = openingAmount.debit();
        BigDecimal creditAmount = openingAmount.credit();
        List<InitialBalanceDetailRecord> details = request.combinations() != null || !combinations.isEmpty() ? List.of()
            : request.amount() != null && request.details() == null && existing != null
                ? existing.details() : businessDetails(request.details(), context.readScope);
        validateDetails(debitAmount, creditAmount, details);
        if (combinations.isEmpty() && request.combinations() == null) {
            validateBusinessRules(subject, details, target.rules(), targetRequirements, IllegalArgumentException::new);
            if (source != target && sourceRequirements.isPresent()) {
                validateCompleteDetails(details == null ? List.of() : details, sourceRequirements.get(),
                    IllegalArgumentException::new);
            }
        } else if (source != target && (sourceRequirements.isPresent() || targetRequirements.isPresent())) {
            validateCombinationDimensions(combinations, combinationRequirements(sourceSubject, source, sourceRequirements));
        }
        EnabledAccountingPeriodResponse period = before.period();
        context.period = period;
        InitialBalanceRecord saved = new InitialBalanceRecord(request.tenantCode(), request.year(),
            existing == null ? context.trustedYear.getVersionCode() : existing.versionCode(), period.periodId(),
            subjectCode, debitAmount, creditAmount, normalizeInitialDate(period.startDate(), request.initialDate()),
            savedRemark(request, existing), details, openingAmount.direction(), openingAmount.text(), combinations);
        if (sameSavedBalance(saved, existing)) {
            context.completeWithoutChange();
            return savedBalanceResponse(before, subjectCode);
        }
        context.beforeSnapshot = balanceObjectSnapshot(before, subjectCode);
        context.beforeMutation();
        if (businessMapper.clearBusinessDetails(context.writeScope, period.periodId(), subjectCode)
                != detailCount(existing)) throw invalidBusinessWrite();
        businessMapper.saveBusinessRecord(context.writeScope, saved);
        if (request.combinations() != null) {
            markCombinationValuesUsed(context, combinations);
            businessMapper.clearCombinations(context.writeScope, period.periodId(), subjectCode,
                existing == null ? List.of() : existing.combinations());
            businessMapper.writeCombinations(context.writeScope, period.periodId(), subjectCode, combinations);
        }
        if (details != null) {
            for (int index = 0; index < details.size(); index++) {
                if (businessMapper.addBusinessDetail(context.writeScope, period.periodId(), subjectCode,
                    index + 1, details.get(index)) != 1) throw invalidBusinessWrite();
            }
        }
        if (subjectService.markBusinessSubjectUsed(context.readScope, context.writeScope, subjectCode, "期初余额") != 1) {
            throw new TenantLifecycleFenceException("期初科目使用引用未确认");
        }
        businessMapper.clearTrialForManage(context.writeScope);
        BusinessBalanceRead after = projectBusinessBalances(context.readScope, null, null, null);
        if (!sameSavedBalance(saved, after.records().get(subjectCode))) throw invalidBusinessWrite();
        requireClearedTrialState(context.year, before.state(), after.state());
        context.afterSnapshot = balanceObjectSnapshot(after, subjectCode);
        return savedBalanceResponse(after, subjectCode);
    }

    private static InitialBalanceRowResponse savedBalanceResponse(BusinessBalanceRead result, String subjectCode) {
        return result.response().rows().stream().filter(row -> subjectCode.equals(row.subjectCode())).findFirst()
            .orElseThrow(() -> new TenantLifecycleFenceException("期初保存结果无法核实"));
    }

    public record AuxiliarySupplementResult(int year, String periodId, String subjectCode,
        String stableSubjectId, String expectedState, boolean changed) { }

    private record BalanceSupplementPlan(InitialBalanceAuxiliarySupplementRequest.Target target,
        InitialBalanceRecord original, InitialBalanceRecord proposed, boolean changed) { }

    public String openingAuxiliarySupplementState(String tenantCode, int year, String periodId, String subjectCode,
        String stableSubjectId) {
        return readOpeningSupplement(tenantCode, year, periodId, subjectCode, stableSubjectId,
            (context, before) -> openingSupplementState(before, subjectCode, stableSubjectId));
    }

    public AuxiliarySupplementEditorState openingAuxiliarySupplementEditor(long ruleId, String tenantCode, int year,
        String periodId, String subjectCode, String stableSubjectId) {
        return readOpeningSupplement(tenantCode, year, periodId, subjectCode, stableSubjectId, (context, before) -> {
            var original = before.records().get(subjectCode);
            if (original.details() != null && !original.details().isEmpty()) {
                throw new BusinessException(2210, "原期初平面辅助明细缺少完整分配，无法从清单直接重建", HttpStatus.CONFLICT);
            }
            String debit = original.debitAmount().toPlainString();
            String credit = original.creditAmount().toPlainString();
            String direction = original.balanceDirection();
            var groups = original.combinations().isEmpty() ? List.of(new AuxiliarySupplementEditorState.Group(debit, credit, List.of()))
                : original.combinations().stream().map(group -> new AuxiliarySupplementEditorState.Group(
                    "借".equals(direction) ? group.amount().toPlainString() : "0",
                    "贷".equals(direction) ? group.amount().toPlainString() : "0", group.items().stream()
                        .map(item -> new AuxiliarySupplementEditorState.Item(item.dimTypeId(), item.valueId(), item.valueName())).toList())).toList();
            var target = before.targets().get(subjectCode);
            var version = before.versions().get(target.versionCode());
            if (version == null || !original.versionCode().equals(target.versionCode())) {
                throw new BusinessException(2210, "原期初科目版本已变化，不能从清单直接补录", HttpStatus.CONFLICT);
            }
            var requirements = openingSupplementRequirements(context.readScope, ruleId, target, version, version.completeRequirements(target));
            return new AuxiliarySupplementEditorState(openingSupplementState(before, subjectCode, stableSubjectId),
                debit, credit, direction, groups, auxiliaryService.supplementEditorOptions(context.readScope, requirements));
        });
    }

    private <T> T readOpeningSupplement(String tenantCode, int year, String periodId, String subjectCode, String stableSubjectId,
        java.util.function.BiFunction<BusinessWriteContext, BusinessBalanceRead, T> read) {
        if (tenantCode == null || tenantCode.isBlank() || year <= 0 || year > 9999 || periodId == null || periodId.isBlank()
            || subjectCode == null || subjectCode.isBlank() || stableSubjectId == null || stableSubjectId.isBlank()) {
            throw new IllegalArgumentException("期初辅助维度补录前序参数无效");
        }
        return executeBusinessWrite(tenantCode, year, AccountingBusinessAction.BALANCE_MANAGE, "supplement",
            "期初辅助维度补录", subjectCode, "读取期初辅助维度补录前序", context -> {
                var before = readSupplementableBalances(context);
                requireSupplementBalance(before, periodId, subjectCode, stableSubjectId);
                T result = read.apply(context, before);
                context.completeWithoutChange();
                return result;
            });
    }

    public List<AuxiliarySupplementResult> supplementOpeningAuxiliaries(long ruleId, InitialBalanceAuxiliarySupplementRequest request) {
        if (request == null) throw new IllegalArgumentException("期初辅助维度补录请求不能为空");
        var grouped = new TreeMap<Integer, List<InitialBalanceAuxiliarySupplementRequest.Target>>();
        for (var target : request.targets()) grouped.computeIfAbsent(target.year(), ignored -> new ArrayList<>()).add(target);
        return executeBalanceTransaction(failureIntent -> {
            var results = new LinkedHashMap<InitialBalanceAuxiliarySupplementRequest.Target, AuxiliarySupplementResult>();
            for (var group : grouped.entrySet()) {
                int year = group.getKey();
                results.putAll(executeBusinessWriteInCurrentTransaction(request.tenantCode(), year,
                    AccountingBusinessAction.BALANCE_MANAGE, "supplement", "期初辅助维度补录", Integer.toString(year),
                    "补录期初辅助维度", context -> supplementOpeningYear(context, ruleId, group.getValue(), request.reason()), failureIntent));
            }
            return request.targets().stream().map(results::get).toList();
        });
    }

    private Map<InitialBalanceAuxiliarySupplementRequest.Target, AuxiliarySupplementResult> supplementOpeningYear(
        BusinessWriteContext context, long ruleId, List<InitialBalanceAuxiliarySupplementRequest.Target> targets, String reason) {
        var before = readSupplementableBalances(context);
        context.proposedFlags(TenantBusinessAuditWriter.FlagAssignment.PRESERVE,
            TenantBusinessAuditWriter.FlagAssignment.SET_NULL);
        var plans = new ArrayList<BalanceSupplementPlan>();
        for (var target : targets) plans.add(planOpeningSupplement(context, before, ruleId, target));

        var changes = plans.stream().filter(BalanceSupplementPlan::changed).toList();
        BusinessBalanceRead after = before;
        if (changes.isEmpty()) {
            context.completeWithoutChange();
        } else {
            context.beforeSnapshot = balanceSupplementSnapshot(before, changes, null);
            context.beforeMutation();
            for (var change : changes) {
                var original = change.original();
                String subjectCode = original.subjectCode();
                if (businessMapper.clearBusinessDetails(context.writeScope, original.periodId(), subjectCode)
                    != detailCount(original)) throw invalidBusinessWrite();
                businessMapper.clearCombinations(context.writeScope, original.periodId(), subjectCode, original.combinations());
                markCombinationValuesUsed(context, change.proposed().combinations());
                businessMapper.writeCombinations(context.writeScope, original.periodId(), subjectCode, change.proposed().combinations());
            }
            businessMapper.clearTrialForManage(context.writeScope);
            after = projectBusinessBalances(context.readScope, null, null, null);
            requireClearedTrialState(context.year, before.state(), after.state());
            for (var plan : plans) {
                if (!sameSavedBalance(plan.proposed(), after.records().get(plan.target().subjectCode()))) {
                    throw invalidBusinessWrite();
                }
            }
            context.afterSnapshot = balanceSupplementSnapshot(after, changes, reason);
        }
        var result = new LinkedHashMap<InitialBalanceAuxiliarySupplementRequest.Target, AuxiliarySupplementResult>();
        for (var plan : plans) {
            var target = plan.target();
            result.put(target, new AuxiliarySupplementResult(target.year(), target.periodId(), target.subjectCode(),
                target.stableSubjectId(), openingSupplementState(after, target.subjectCode(), target.stableSubjectId()), plan.changed()));
        }
        return result;
    }

    private BusinessBalanceRead readSupplementableBalances(BusinessWriteContext context) {
        var before = projectBusinessBalances(context.readScope, null, null, null, context);
        context.capture(before);
        if (businessMapper.hasPostedOrUnverifiedVouchers(context.readScope)) {
            throw new BusinessException(2210, "年度已有记账或记账事实无法核实，期初须走正式调整", HttpStatus.CONFLICT);
        }
        ensureEditableBusiness(before);
        return before;
    }

    private InitialBalanceRecord requireSupplementBalance(BusinessBalanceRead before, String periodId, String subjectCode,
        String stableSubjectId) {
        if (!before.period().periodId().equals(periodId)) {
            throw new BusinessException(2210, "原期初期间已变化，请刷新", HttpStatus.CONFLICT);
        }
        var original = before.records().get(subjectCode);
        var target = before.targets().get(subjectCode);
        if (original == null || target == null) throw new BusinessException(2004, "原期初科目记录不存在", HttpStatus.NOT_FOUND);
        var sourceVersion = before.versions().get(original.versionCode());
        var source = sourceVersion == null ? null : sourceVersion.subjects().get(subjectCode);
        if (stableSubjectId == null || source == null || !stableSubjectId.equals(source.stableSubjectId())
            || !stableSubjectId.equals(target.stableSubjectId())) {
            throw new BusinessException(2210, "原期初科目的稳定身份或当前承接无法核实", HttpStatus.CONFLICT);
        }
        if (original.balanceDirection() == null || !original.balanceDirection().equals(storedBalanceDirection(original))
            || original.debitAmount() == null || original.creditAmount() == null) {
            throw new BusinessException(2210, "原期初的金额或方向无法核实", HttpStatus.CONFLICT);
        }
        if (original.details() != null && original.details().stream()
            .anyMatch(detail -> detail.remark() != null && !detail.remark().isBlank())) {
            throw new BusinessException(2210, "原辅助明细含备注，当前补录不能覆盖这些原文", HttpStatus.CONFLICT);
        }
        validateSubject(target);
        return original;
    }

    private BalanceSupplementPlan planOpeningSupplement(BusinessWriteContext context, BusinessBalanceRead before, long ruleId,
        InitialBalanceAuxiliarySupplementRequest.Target target) {
        String subjectCode = target.subjectCode();
        context.subjectCode = subjectCode;
        var original = requireSupplementBalance(before, target.periodId(), subjectCode, target.stableSubjectId());
        context.originalRecord = original;
        if (!target.expectedState().equals(openingSupplementState(before, subjectCode, target.stableSubjectId()))) {
            throw new BusinessException(52033, "原期初已变化，请刷新后重新确认补录范围", HttpStatus.CONFLICT);
        }
        var targetSubject = before.targets().get(subjectCode);
        var targetVersion = before.versions().get(targetSubject.versionCode());
        var sourceVersion = before.versions().get(original.versionCode());
        if (targetVersion == null || sourceVersion == null) throw invalidBusinessWrite();
        var sourceSubject = sourceVersion.subjects().get(subjectCode);
        var targetRequirements = targetVersion.completeRequirements(targetSubject);
        var sourceRequirements = sourceVersion == targetVersion ? targetRequirements : sourceVersion.completeRequirements(sourceSubject);
        requireCompatibleRuleSubject(sourceSubject, targetSubject, sourceRequirements, targetRequirements);

        var requirements = openingSupplementRequirements(context.readScope, ruleId, targetSubject, targetVersion, targetRequirements);
        var groups = resolveCombinations(target.combinations(), context.readScope, requirements);
        validateCombinationDimensions(groups, requirements);
        if (sourceVersion != targetVersion) {
            validateCombinationDimensions(groups, combinationRequirements(sourceSubject, sourceVersion, sourceRequirements));
        }
        var expectedTotal = "借".equals(original.balanceDirection()) ? original.debitAmount() : original.creditAmount();
        if (expectedTotal.signum() < 0 || combinationTotal(groups).compareTo(expectedTotal) != 0) {
            throw new BusinessException(2203, "补录组合金额须与原期初的方向和金额一致", HttpStatus.BAD_REQUEST);
        }
        var proposed = new InitialBalanceRecord(original.tenantCode(), original.year(), original.versionCode(), original.periodId(),
            original.subjectCode(), original.debitAmount(), original.creditAmount(), original.initialDate(), original.remark(),
            original.details() == null ? null : List.of(), original.balanceDirection(), original.amountText(), groups);
        return new BalanceSupplementPlan(target, original, proposed, !sameSavedBalance(proposed, original));
    }

    private Map<String, Boolean> openingSupplementRequirements(AccountingBusinessReadScope scope, long ruleId,
        AccountingSubjectResponse subject, VersionFacts version, Optional<Map<String, Dimension>> current) {
        var requirements = new LinkedHashMap<>(combinationRequirements(subject, version, current));
        auxiliaryService.supplementRequirements(scope, ruleId, "期初", subject, version.subjects().values())
            .forEach((dimension, definition) -> requirements.merge(dimension, definition.required(), Boolean::logicalOr));
        return requirements;
    }

    private String openingSupplementState(BusinessBalanceRead facts, String subject, String stableSubjectId) {
        var snapshot = balanceObjectSnapshot(facts, subject);
        try {
            String source = "initial-balance.auxiliary-supplement.v1\n" + stableSubjectId + "\n" + snapshot;
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("JDK未提供SHA-256", unavailable);
        }
    }

    private record BalanceSupplementAuditRow(String stableSubjectId, BalanceAuditRecord record) { }

    private record BalanceSupplementAuditSnapshot(String tenantCode, int year, String periodId, String reason,
        List<BalanceSupplementAuditRow> rows, Integer sealed, Integer balanced) { }

    private String balanceSupplementSnapshot(BusinessBalanceRead read, List<BalanceSupplementPlan> changes, String reason) {
        var rows = changes.stream().map(change -> new BalanceSupplementAuditRow(change.target().stableSubjectId(),
            BalanceAuditRecord.from(read.records().get(change.target().subjectCode())))).toList();
        return auditJson(new BalanceSupplementAuditSnapshot(read.response().tenantCode(), read.response().year(),
            read.period().periodId(), reason, rows, read.state() == null ? null : read.state().getSealed(),
            read.state() == null ? null : read.state().getBalanced()));
    }

    private void deleteBusiness(BusinessWriteContext context, String subjectCode) {
        context.subjectCode = subjectCode;
        BusinessBalanceRead before = projectBusinessBalances(context.readScope, null, null, null, context);
        context.capture(before);
        context.proposedFlags(TenantBusinessAuditWriter.FlagAssignment.PRESERVE,
            TenantBusinessAuditWriter.FlagAssignment.SET_NULL);
        ensureEditableBusiness(before);
        InitialBalanceRecord existing = before.records().get(subjectCode);
        context.originalRecord = existing;
        context.period = before.period();
        if (existing == null) {
            context.completeWithoutChange();
            return;
        }
        context.beforeSnapshot = balanceObjectSnapshot(before, subjectCode);
        context.beforeMutation();
        businessMapper.clearCombinations(context.writeScope, before.period().periodId(), subjectCode, existing.combinations());
        if (businessMapper.clearBusinessDetails(context.writeScope, before.period().periodId(), subjectCode)
                != detailCount(existing)) throw invalidBusinessWrite();
        if (businessMapper.deleteBusinessMaster(context.writeScope, before.period().periodId(), subjectCode) != 1)
            throw invalidBusinessWrite();
        businessMapper.clearTrialForManage(context.writeScope);
        BusinessBalanceRead after = projectBusinessBalances(context.readScope, null, null, null);
        if (after.records().containsKey(subjectCode)) throw invalidBusinessWrite();
        requireClearedTrialState(context.year, before.state(), after.state());
        context.afterSnapshot = balanceObjectSnapshot(after, subjectCode);
    }

    private InitialBalanceTrialResponse trialBusiness(BusinessWriteContext context) {
        BusinessBalanceRead before = projectBusinessBalances(context.readScope, null, null, null, context);
        context.capture(before);
        context.period = before.period();
        validateYearAllocations(before);
        boolean balanced = before.response().summary().balanced();
        context.proposedFlags(TenantBusinessAuditWriter.FlagAssignment.PRESERVE,
            balanced ? TenantBusinessAuditWriter.FlagAssignment.SET_ONE : TenantBusinessAuditWriter.FlagAssignment.SET_ZERO);
        int expectedBalanced = balanced ? 1 : 0;
        BusinessBalanceRead after = before;
        if (before.state() != null && Integer.valueOf(expectedBalanced).equals(before.state().getBalanced())) {
            context.completeWithoutChange();
        } else {
            context.beforeSnapshot = balanceSetSnapshot(before);
            context.beforeMutation();
            requireYearStateWrite(businessMapper.markTrial(context.trialScope, balanced));
            after = projectBusinessBalances(context.readScope, null, null, null);
            requireYearState(context.year, after.state(), before.state() == null ? null : before.state().getSealed(),
                expectedBalanced);
            context.afterSnapshot = balanceSetSnapshot(after);
        }
        InitialBalanceSummaryResponse summary = after.response().summary();
        return new InitialBalanceTrialResponse(context.tenantCode, context.year, summary.debitTotal(),
            summary.creditTotal(), summary.difference(), summary.balanced(), after.response().sealed(), true);
    }

    private InitialBalanceSealStatusResponse sealBusiness(BusinessWriteContext context) {
        BusinessBalanceRead before = projectBusinessBalances(context.readScope, null, null, null, context);
        context.capture(before);
        context.period = before.period();
        context.originalFlags(before.state());
        context.proposedFlags(TenantBusinessAuditWriter.FlagAssignment.SET_ONE,
            TenantBusinessAuditWriter.FlagAssignment.PRESERVE);
        context.beforeSnapshot = stateSnapshot(context.tenantCode, context.year, before.state());
        if (before.state() == null || !Integer.valueOf(1).equals(before.state().getBalanced())) {
            throw new BusinessException(2211, "请先执行试算平衡", HttpStatus.BAD_REQUEST);
        }
        if (!before.response().summary().balanced()) {
            throw new BusinessException(2212, "试算不平衡，不能封存", HttpStatus.BAD_REQUEST);
        }
        if (before.response().sealed()) {
            context.completeWithoutChange();
            return new InitialBalanceSealStatusResponse(context.tenantCode, context.year, true, true);
        }
        validateYearAllocations(before);
        context.beforeMutation();
        requireYearStateWrite(businessMapper.sealYear(context.writeScope));
        InitialBalanceYearStateRow after = businessMapper.findBusinessYearState(context.readScope);
        requireYearState(context.year, after, 1, before.state().getBalanced());
        context.afterSnapshot = stateSnapshot(context.tenantCode, context.year, after);
        return new InitialBalanceSealStatusResponse(context.tenantCode, context.year, true,
            after != null && Integer.valueOf(1).equals(after.getBalanced()));
    }

    private void validateYearAllocations(BusinessBalanceRead read) {
        for (var record : read.records().values()) {
            var subject = read.targets().get(record.subjectCode());
            var target = read.versions().get(subject.versionCode());
            var source = read.versions().get(record.versionCode());
            var sourceSubject = source.subjects().get(record.subjectCode());
            var targetRequirements = target.completeRequirements(subject);
            var sourceRequirements = source == target ? targetRequirements : source.completeRequirements(sourceSubject);
            if (targetRequirements.isEmpty() && sourceRequirements.isEmpty()) continue;
            requireCompatibleRuleSubject(sourceSubject, subject, sourceRequirements, targetRequirements);
            if (record.combinations().isEmpty()) {
                // 普通明细在读取年度事实时已按目标版核对，这里补核原来源版。
                if (source != target && sourceRequirements.isPresent()) {
                    validateCompleteDetails(record.details() == null ? List.of() : record.details(),
                        sourceRequirements.get(), TenantLifecycleFenceException::new);
                }
            } else {
                validateCombinationDimensions(record.combinations(), combinationRequirements(subject, target, targetRequirements));
                if (source != target) {
                    validateCombinationDimensions(record.combinations(),
                        combinationRequirements(sourceSubject, source, sourceRequirements));
                }
            }
        }
    }

    private InitialBalanceSealStatusResponse unsealBusiness(BusinessWriteContext context) {
        BusinessBalanceRead before = projectBusinessBalances(context.readScope, null, null, null, context);
        context.capture(before);
        context.period = before.period();
        context.originalFlags(before.state());
        context.proposedFlags(TenantBusinessAuditWriter.FlagAssignment.SET_ZERO,
            TenantBusinessAuditWriter.FlagAssignment.SET_NULL);
        if (!before.response().sealed()) {
            context.completeWithoutChange();
            return new InitialBalanceSealStatusResponse(context.tenantCode, context.year, false,
                before.state() != null && Integer.valueOf(1).equals(before.state().getBalanced()));
        }
        context.beforeSnapshot = stateSnapshot(context.tenantCode, context.year, before.state());
        context.beforeMutation();
        requireYearStateWrite(businessMapper.unsealYear(context.writeScope));
        InitialBalanceYearStateRow after = businessMapper.findBusinessYearState(context.readScope);
        requireYearState(context.year, after, 0, null);
        context.afterSnapshot = stateSnapshot(context.tenantCode, context.year, after);
        return new InitialBalanceSealStatusResponse(context.tenantCode, context.year, false, false);
    }

    private void clearBusiness(BusinessWriteContext context) {
        BusinessBalanceRead before = projectBusinessBalances(context.readScope, null, null, null, context);
        context.capture(before);
        context.proposedFlags(TenantBusinessAuditWriter.FlagAssignment.PRESERVE,
            TenantBusinessAuditWriter.FlagAssignment.SET_NULL);
        ensureEditableBusiness(before);
        context.period = before.period();
        context.originalFlags(before.state());
        if (before.records().isEmpty()) {
            context.completeWithoutChange();
            return;
        }
        context.beforeSnapshot = balanceSetSnapshot(before);
        context.beforeMutation();
        var originalCombinations = before.records().values().stream().flatMap(record -> record.combinations().stream()).toList();
        businessMapper.clearCombinations(context.writeScope, before.period().periodId(), null, originalCombinations);
        int expectedDetails = before.records().values().stream().mapToInt(InitialBalanceService::detailCount).sum();
        if (businessMapper.deleteAllBusinessDetailsByPeriod(context.writeScope, before.period().periodId())
                != expectedDetails) throw invalidBusinessWrite();
        if (businessMapper.deleteAllBusinessRecordsByPeriod(context.writeScope, before.period().periodId())
                != before.records().size()) throw invalidBusinessWrite();
        businessMapper.clearTrialForManage(context.writeScope);
        BusinessBalanceRead after = projectBusinessBalances(context.readScope, null, null, null);
        if (!after.records().isEmpty()) throw invalidBusinessWrite();
        requireClearedTrialState(context.year, before.state(), after.state());
        context.afterSnapshot = balanceSetSnapshot(after);
    }

    private static int detailCount(InitialBalanceRecord record) {
        return record == null || record.details() == null ? 0 : record.details().size();
    }

    private static boolean sameSavedBalance(InitialBalanceRecord expected, InitialBalanceRecord actual) {
        if (actual == null || !expected.tenantCode().equals(actual.tenantCode()) || expected.year() != actual.year()
            || !expected.periodId().equals(actual.periodId()) || !expected.subjectCode().equals(actual.subjectCode())
            || !expected.versionCode().equals(actual.versionCode()) || !Objects.equals(expected.initialDate(), actual.initialDate())
            || expected.debitAmount().compareTo(actual.debitAmount()) != 0
            || expected.creditAmount().compareTo(actual.creditAmount()) != 0
            || !Objects.equals(expected.balanceDirection(), actual.balanceDirection())
            || !Objects.equals(expected.amountText(), actual.amountText()) || !Objects.equals(expected.remark(), actual.remark())
            || !sameSavedDetails(expected.details(), actual.details())) return false;
        if (expected.combinations().size() != actual.combinations().size()) return false;
        for (int i = 0; i < expected.combinations().size(); i++) {
            var requested = expected.combinations().get(i);
            var written = actual.combinations().get(i);
            if (!requested.key().equals(written.key()) || requested.amount().compareTo(written.amount()) != 0
                || !Objects.equals(requested.amountText(), written.amountText()) || !requested.items().equals(written.items())) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameSavedDetails(List<InitialBalanceDetailRecord> expected, List<InitialBalanceDetailRecord> actual) {
        if (expected == null || actual == null) return expected == actual;
        if (expected.size() != actual.size()) return false;
        for (int i = 0; i < expected.size(); i++) {
            var requested = expected.get(i);
            var written = actual.get(i);
            if (!Objects.equals(requested.dimCode(), written.dimCode()) || !Objects.equals(requested.valueCode(), written.valueCode())
                || !Objects.equals(requested.dimensionName(), written.dimensionName())
                || !Objects.equals(requested.dimensionValue(), written.dimensionValue())
                || !Objects.equals(requested.remark(), written.remark())
                || requested.debitAmount().compareTo(written.debitAmount()) != 0
                || requested.creditAmount().compareTo(written.creditAmount()) != 0) return false;
        }
        return true;
    }

    private static void requireClearedTrialState(int year, InitialBalanceYearStateRow before, InitialBalanceYearStateRow after) {
        if (before == null) {
            if (after != null) throw invalidBusinessWrite();
        } else {
            requireYearState(year, after, before.getSealed(), null);
        }
    }

    private static void requireYearStateWrite(int affected) {
        // MySQL 的单行插入返回 1，单行 ON DUPLICATE KEY UPDATE 实际更新可返回 2。
        if (affected != 1 && affected != 2) throw invalidBusinessWrite();
    }

    private static void requireYearState(int year, InitialBalanceYearStateRow state, Integer sealed, Integer balanced) {
        if (state == null || state.getYear() != year || !Objects.equals(sealed, state.getSealed())
            || !Objects.equals(balanced, state.getBalanced())) throw invalidBusinessWrite();
    }

    private static TenantLifecycleFenceException invalidBusinessWrite() {
        return new TenantLifecycleFenceException("期初业务写入与实际结果不一致");
    }

    private void ensureEditableBusiness(BusinessBalanceRead read) {
        if (read.response().sealed()) throw new BusinessException(2210, "期初余额已封存，不能修改", HttpStatus.BAD_REQUEST);
    }

    private List<InitialBalanceDetailRecord> businessDetails(List<InitialBalanceDetailRequest> requests,
        AccountingBusinessReadScope scope) {
        if (requests == null) return null;
        if (requests.isEmpty()) return List.of();
        List<InitialBalanceDetailRecord> details = new ArrayList<>();
        for (InitialBalanceDetailRequest request : requests) {
            if (request == null || request.dimensionName() == null || request.dimensionName().isBlank()
                || request.dimensionValue() == null || request.dimensionValue().isBlank()) {
                throw new BusinessException(2204, "辅助核算明细必须填写维度和值", HttpStatus.BAD_REQUEST);
            }
            String dimensionName = request.dimensionName().trim();
            String dimensionValue = request.dimensionValue();
            AuxiliaryValueIdentity identity = auxiliaryService.resolveEnabledValueByExactNames(scope,
                dimensionName, dimensionValue).orElseThrow(() ->
                    new BusinessException(2204, "辅助核算维度或值不存在、重复或已停用", HttpStatus.BAD_REQUEST));
            details.add(new InitialBalanceDetailRecord(identity.dimCode(), identity.valueCode(), dimensionName,
                dimensionValue, balanceAmount(request.debitAmount(), 2203), balanceAmount(request.creditAmount(), 2203),
                request.remark() == null ? "" : request.remark().trim()));
        }
        return List.copyOf(details);
    }

    public InitialBalanceRowResponse save(String subjectCode, InitialBalanceSaveRequest request) {
        if (routed()) {
            return executeBusinessWrite(request.tenantCode(), request.year(), AccountingBusinessAction.BALANCE_MANAGE,
                "save", "期初余额", balanceAuditTarget(request.year(), null, subjectCode), "期初余额维护",
                context -> saveBusiness(context, subjectCode, request, null));
        }
        return executeLegacyWrite(() -> saveLegacy(subjectCode, request, null));
    }

    private InitialBalanceRowResponse saveLegacy(String subjectCode, InitialBalanceSaveRequest request, String importedDirection) {
        if (request.combinations() != null) throw new IllegalArgumentException("当前企业期初组合保存入口不可用");
        boolean lockHeldBefore = hasTenantYearLock(request.tenantCode(), request.year());
        acquireTenantYearLock(request.tenantCode(), request.year());
        try {
            lifecycleWriteGuard.lockForEnabledTenant(request.tenantCode());
            ensureEditable(request.tenantCode(), request.year());
            AccountingSubjectResponse subject = subjectService.find(request.tenantCode(), request.year(), subjectCode);
            validateSubject(subject);
            EnabledAccountingPeriodResponse period = enabledPeriod(request.tenantCode(), request.year());
            InitialBalanceRecord existing = repository.find(request.tenantCode(), request.year(), period.periodId(), subjectCode).orElse(null);
            OpeningAmount openingAmount = openingAmount(subject, existing, request, importedDirection);
            BigDecimal debitAmount = openingAmount.debit();
            BigDecimal creditAmount = openingAmount.credit();
            List<InitialBalanceDetailRecord> details = request.amount() != null && request.details() == null && existing != null
                ? existing.details() : details(request.details());
            validateRequiredAuxiliaryDetails(subject, request.tenantCode(), details);
            validateDetails(debitAmount, creditAmount, details);
            LocalDate initialDate = normalizeInitialDate(period.startDate(), request.initialDate());
            InitialBalanceRecord saved = repository.save(new InitialBalanceRecord(
                request.tenantCode(),
                request.year(),
                subject.versionCode(),
                period.periodId(),
                subjectCode,
                debitAmount,
                creditAmount,
                initialDate,
                savedRemark(request, existing),
                details,
                openingAmount.direction(),
                openingAmount.text()
            ));
            repository.clearTrial(request.tenantCode(), request.year());
            subjectService.markUsed(request.tenantCode(), request.year(), subjectCode, "期初余额");
            return row(subject, subjectService.tree(request.tenantCode(), request.year()).subjects(), saved, period.periodId());
        } finally {
            if (!lockHeldBefore) {
                markTenantYearLockReleaseReady(request.tenantCode(), request.year());
            }
        }
    }

    public void delete(String tenantCode, int year, String subjectCode) {
        if (routed()) {
            executeBusinessWrite(tenantCode, year, AccountingBusinessAction.BALANCE_MANAGE,
                "delete", "期初余额", balanceAuditTarget(year, null, subjectCode), "删除期初余额",
                context -> { deleteBusiness(context, subjectCode); return null; });
            return;
        }
        executeLegacyWrite(() -> { deleteLegacy(tenantCode, year, subjectCode); return null; });
    }

    private void deleteLegacy(String tenantCode, int year, String subjectCode) {
        boolean lockHeldBefore = hasTenantYearLock(tenantCode, year);
        acquireTenantYearLock(tenantCode, year);
        try {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
            ensureEditable(tenantCode, year);
            repository.delete(tenantCode, year, enabledPeriod(tenantCode, year).periodId(), subjectCode);
            repository.clearTrial(tenantCode, year);
        } finally {
            if (!lockHeldBefore) {
                markTenantYearLockReleaseReady(tenantCode, year);
            }
        }
    }

    public InitialBalanceExportResponse template(String format) {
        if (isExcel(format)) {
            return new InitialBalanceExportResponse(
                "initial-balance-template.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                InitialBalanceXlsxSupport.toBase64Workbook(List.of(
                    importHeaders(),
                    List.of("1001", "借", "100.00", "2026-01-01", "示例")
                ))
            );
        }
        requireCsv(format);
        return new InitialBalanceExportResponse(
            "initial-balance-template.csv",
            "text/csv;charset=UTF-8",
            String.join(",", importHeaders()) + "\n1001,借,100.00,2026-01-01,示例\n"
        );
    }

    public InitialBalanceImportResult importCsv(String tenantCode, int year, byte[] contentBytes) {
        rejectImportInsideTransaction();
        prepareImport(tenantCode, year);
        String content = new String(contentBytes, StandardCharsets.UTF_8).replace("\uFEFF", "");
        return importRows(tenantCode, year, parseCsvRows(content));
    }

    public InitialBalanceImportResult importExcel(String tenantCode, int year, byte[] contentBytes) {
        rejectImportInsideTransaction();
        prepareImport(tenantCode, year);
        return importRows(tenantCode, year, InitialBalanceXlsxSupport.readRows(contentBytes));
    }

    public InitialBalanceImportResult pasteCsv(InitialBalancePasteRequest request) {
        rejectImportInsideTransaction();
        prepareImport(request.tenantCode(), request.year());
        return importRows(request.tenantCode(), request.year(), parseCsvRows(request.content()));
    }

    public InitialBalanceExportResponse export(String tenantCode, int year, String format) {
        return export(tenantCode, year, format, null, null, null);
    }

    public InitialBalanceExportResponse export(String tenantCode, int year, String format, String category, String keyword, String auxiliaryStatus) {
        if (routed()) {
            return businessWriteTransaction.execute(status -> exportBusiness(tenantCode, year, format,
                category, keyword, auxiliaryStatus));
        }
        return businessReadTransaction.execute(status -> exportLegacy(tenantCode, year, format,
            category, keyword, auxiliaryStatus));
    }

    private InitialBalanceExportResponse exportLegacy(String tenantCode, int year, String format,
        String category, String keyword, String auxiliaryStatus) {
        boolean lockHeldBefore = hasTenantYearLock(tenantCode, year);
        try {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
            return exportRows(tenantCode, year, format,
                listLegacy(tenantCode, year, category, keyword, auxiliaryStatus, true));
        } finally {
            if (!lockHeldBefore) {
                markTenantYearLockReleaseReady(tenantCode, year);
            }
        }
    }

    private InitialBalanceExportResponse exportBusiness(String tenantCode, int year, String format,
        String category, String keyword, String auxiliaryStatus) {
        requireBusinessDependencies();
        AccountingBusinessAction action = AccountingBusinessAction.BALANCE_EXPORT;
        Route route = routes.currentView();
        TrustedBusinessYearContext trustedYear = routes.resolveAccountingBusinessYear(route, action, year);
        try (var scope = routes.currentAccountingBusinessRead(route, action, trustedYear)) {
            requireTenant(scope, tenantCode);
            var read = projectBusinessBalances(scope, category, keyword, auxiliaryStatus);
            var file = exportRows(tenantCode, year, format, read.response());
            var facts = auditJson.createObjectNode().put("year", scope.getYear())
                .put("periodId", read.period().periodId()).put("versionCode", scope.getVersionCode())
                .put("sealed", read.response().sealed()).put("category", category).put("auxiliaryStatus", auxiliaryStatus)
                .put("keywordFiltered", keyword != null && !keyword.isBlank()).put("format", isExcel(format) ? "XLSX" : "CSV");
            var subjects = facts.putArray("subjectCodes");
            read.response().rows().stream().filter(InitialBalanceRowResponse::leaf)
                .forEach(row -> subjects.add(row.subjectCode()));
            facts.put("rowCount", subjects.size());
            var auditScope = routes.currentInitialBalanceExportAuditAppend(scope);
            businessAuditWriter.begin(auditScope, new TenantBusinessAuditWriter.ActionFacts(
                "INITIAL_BALANCE", "export", "期初年度", Integer.toString(scope.getYear()), "导出期初余额"))
                .appendSuccess("{}", facts.toString());
            return file;
        }
    }

    private InitialBalanceExportResponse exportRows(String tenantCode, int year, String format, InitialBalanceListResponse list) {
        List<List<String>> rows = new ArrayList<>();
        rows.add(exportHeaders());
        for (InitialBalanceRowResponse row : list.rows()) {
            if (row.leaf()) rows.add(List.of(row.subjectCode(), row.subjectName(), row.debitAmount().toPlainString(),
                row.creditAmount().toPlainString(), row.initialDate() == null ? "" : row.initialDate().toString(), row.remark()));
        }
        if (isExcel(format)) {
            return new InitialBalanceExportResponse("initial-balance-" + tenantCode + "-" + year + ".xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                InitialBalanceXlsxSupport.toBase64Workbook(rows));
        }
        requireCsv(format);
        StringBuilder content = new StringBuilder(String.join(",", exportHeaders())).append('\n');
        rows.stream().skip(1).forEach(row -> content
            .append(csv(row.get(0))).append(',').append(csv(row.get(1))).append(',')
            .append(csv(row.get(2))).append(',').append(csv(row.get(3))).append(',')
            .append(csv(row.get(4))).append(',').append(csv(row.get(5))).append('\n'));
        return new InitialBalanceExportResponse("initial-balance-" + tenantCode + "-" + year + ".csv",
            "text/csv;charset=UTF-8", content.toString());
    }

    public InitialBalanceTrialResponse trial(String tenantCode, int year) {
        if (routed()) {
            return executeBusinessWrite(tenantCode, year, AccountingBusinessAction.BALANCE_TRIAL,
                "trial", "期初年度状态", Integer.toString(year), "执行期初试算",
                this::trialBusiness);
        }
        return executeLegacyWrite(() -> trialLegacy(tenantCode, year));
    }

    private InitialBalanceTrialResponse trialLegacy(String tenantCode, int year) {
        boolean lockHeldBefore = hasTenantYearLock(tenantCode, year);
        acquireTenantYearLock(tenantCode, year);
        try {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
            InitialBalanceListResponse list = listLegacy(tenantCode, year, null, null, null, true);
            repository.markTrialed(tenantCode, year, list.summary().balanced());
            return new InitialBalanceTrialResponse(
                list.tenantCode(),
                list.year(),
                list.summary().debitTotal(),
                list.summary().creditTotal(),
                list.summary().difference(),
                list.summary().balanced(),
                list.sealed(),
                true
            );
        } finally {
            if (!lockHeldBefore) {
                markTenantYearLockReleaseReady(tenantCode, year);
            }
        }
    }

    public InitialBalanceSealStatusResponse seal(String tenantCode, int year) {
        if (routed()) {
            return executeBusinessWrite(tenantCode, year, AccountingBusinessAction.BALANCE_SEAL,
                "seal", "期初年度状态", Integer.toString(year), "封存期初余额", this::sealBusiness);
        }
        return executeLegacyWrite(() -> sealLegacy(tenantCode, year));
    }

    private InitialBalanceSealStatusResponse sealLegacy(String tenantCode, int year) {
        boolean lockHeldBefore = hasTenantYearLock(tenantCode, year);
        acquireTenantYearLock(tenantCode, year);
        try {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
            InitialBalanceListResponse list = listLegacy(tenantCode, year, null, null, null, true);
            if (!repository.isTrialed(tenantCode, year)) {
                throw new BusinessException(2211, "请先执行试算平衡", HttpStatus.BAD_REQUEST);
            }
            if (!list.summary().balanced()) {
                throw new BusinessException(2212, "试算不平衡，不能封存", HttpStatus.BAD_REQUEST);
            }
            repository.seal(tenantCode, year);
            return new InitialBalanceSealStatusResponse(tenantCode, year, true, true);
        } finally {
            if (!lockHeldBefore) {
                markTenantYearLockReleaseReady(tenantCode, year);
            }
        }
    }

    public InitialBalanceSealStatusResponse unseal(String tenantCode, int year) {
        if (routed()) {
            return executeBusinessWrite(tenantCode, year, AccountingBusinessAction.BALANCE_SEAL,
                "unseal", "期初年度状态", Integer.toString(year), "解封期初余额", this::unsealBusiness);
        }
        return executeLegacyWrite(() -> unsealLegacy(tenantCode, year));
    }

    private InitialBalanceSealStatusResponse unsealLegacy(String tenantCode, int year) {
        boolean lockHeldBefore = hasTenantYearLock(tenantCode, year);
        acquireTenantYearLock(tenantCode, year);
        try {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
            repository.unseal(tenantCode, year);
            repository.clearTrial(tenantCode, year);
            return new InitialBalanceSealStatusResponse(tenantCode, year, false, false);
        } finally {
            if (!lockHeldBefore) {
                markTenantYearLockReleaseReady(tenantCode, year);
            }
        }
    }

    public void clearTenantYear(String tenantCode, int year) {
        if (routed()) {
            executeBusinessWrite(tenantCode, year, AccountingBusinessAction.BALANCE_MANAGE,
                "clear", "期初年度状态", Integer.toString(year), "清空年度期初余额",
                context -> { clearBusiness(context); return null; });
            return;
        }
        executeLegacyWrite(() -> { clearLegacy(tenantCode, year); return null; });
    }

    private void clearLegacy(String tenantCode, int year) {
        boolean lockHeldBefore = hasTenantYearLock(tenantCode, year);
        acquireTenantYearLock(tenantCode, year);
        try {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
            ensureEditable(tenantCode, year);
            repository.clearTenantYearAndPeriod(tenantCode, year, enabledPeriod(tenantCode, year).periodId());
            repository.clearTrial(tenantCode, year);
        } finally {
            if (!lockHeldBefore) {
                markTenantYearLockReleaseReady(tenantCode, year);
            }
        }
    }

    private void rejectImportInsideTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("期初余额导入不能在已有事务中调用");
        }
    }

    private void prepareImport(String tenantCode, int year) {
        importPreflightTransaction.executeWithoutResult(status -> {
            if (routed()) {
                requireBusinessDependencies();
                BusinessWriteRoute route = routes.currentExclusiveWrite();
                TrustedBusinessYearContext trustedYear = routes.resolveAccountingBusinessYear(
                    route, AccountingBusinessAction.BALANCE_IMPORT, year);
                try (AccountingBusinessReadScope scope = routes.currentAccountingBusinessRead(
                    route, AccountingBusinessAction.BALANCE_IMPORT, trustedYear)) {
                    requireTenant(scope, tenantCode);
                    boolean lockHeldBefore = hasTenantYearLock(tenantCode, year);
                    acquireTenantYearLock(tenantCode, year);
                    try {
                        scope.checkCurrentAction();
                        BusinessBalanceRead read = projectBusinessBalances(scope, null, null, null);
                        ensureEditableBusiness(read);
                    } finally {
                        if (!lockHeldBefore) markTenantYearLockReleaseReady(tenantCode, year);
                    }
                }
                return;
            }
            boolean lockHeldBefore = hasTenantYearLock(tenantCode, year);
            acquireTenantYearLock(tenantCode, year);
            try {
                if (lifecycleWriteGuard != null) lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
                ensureEditable(tenantCode, year);
                enabledPeriod(tenantCode, year);
            } finally {
                if (!lockHeldBefore) {
                    markTenantYearLockReleaseReady(tenantCode, year);
                }
            }
        });
    }

    private boolean hasTenantYearLock(String tenantCode, int year) {
        return findTenantYearLock(tenantCode, year) != null;
    }

    private void acquireTenantYearLock(String tenantCode, int year) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("期初余额年度锁必须在事务中获取");
        }
        if (findTenantYearLock(tenantCode, year) != null) {
            return;
        }
        String businessKey = tenantYearKey(tenantCode, year);
        ReentrantLock lock = tenantYearLocks[Math.floorMod(businessKey.hashCode(), tenantYearLocks.length)];
        lock.lock();
        TenantYearLockSynchronization synchronization = new TenantYearLockSynchronization(this, lock, businessKey);
        try {
            TransactionSynchronizationManager.registerSynchronization(synchronization);
        } catch (RuntimeException exception) {
            lock.unlock();
            throw exception;
        }
    }

    private TenantYearLockSynchronization findTenantYearLock(String tenantCode, int year) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return null;
        }
        String businessKey = tenantYearKey(tenantCode, year);
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            if (synchronization instanceof TenantYearLockSynchronization registered
                && registered.owner == this
                && registered.businessKey.equals(businessKey)) {
                return registered;
            }
        }
        return null;
    }

    private void markTenantYearLockReleaseReady(String tenantCode, int year) {
        TenantYearLockSynchronization synchronization = findTenantYearLock(tenantCode, year);
        if (synchronization != null) {
            synchronization.registerReleaseSynchronization();
        }
    }

    private String tenantYearKey(String tenantCode, int year) {
        return tenantCode + ":" + year;
    }

    private static final class TenantYearLockSynchronization implements TransactionSynchronization {
        private final InitialBalanceService owner;
        private final ReentrantLock lock;
        private final String businessKey;
        private boolean releaseSynchronizationRegistered;
        private boolean released;

        private TenantYearLockSynchronization(InitialBalanceService owner, ReentrantLock lock, String businessKey) {
            this.owner = owner;
            this.lock = lock;
            this.businessKey = businessKey;
        }

        @Override
        public int getOrder() {
            return Ordered.LOWEST_PRECEDENCE;
        }

        private void registerReleaseSynchronization() {
            if (releaseSynchronizationRegistered || released) {
                return;
            }
            TransactionSynchronizationManager.registerSynchronization(new ReleaseSynchronization(this));
            releaseSynchronizationRegistered = true;
        }

        private void release() {
            if (released) {
                return;
            }
            released = true;
            lock.unlock();
        }

        @Override
        public void afterCompletion(int status) {
            if (!releaseSynchronizationRegistered) {
                release();
            }
        }
    }

    private static final class ReleaseSynchronization implements TransactionSynchronization {
        private final TenantYearLockSynchronization owner;

        private ReleaseSynchronization(TenantYearLockSynchronization owner) {
            this.owner = owner;
        }

        @Override
        public int getOrder() {
            return Ordered.LOWEST_PRECEDENCE;
        }

        @Override
        public void afterCompletion(int status) {
            owner.release();
        }
    }

    private void ensureEditable(String tenantCode, int year) {
        if (repository.isSealed(tenantCode, year)) {
            throw new BusinessException(2210, "期初余额已封存，不能修改", HttpStatus.BAD_REQUEST);
        }
    }

    private EnabledAccountingPeriodResponse enabledPeriod(String tenantCode, int year) {
        return periodService.enabledPeriod(tenantCode, year);
    }

    private LocalDate enabledPeriodStartDate(String tenantCode, int year) {
        return enabledPeriod(tenantCode, year).startDate();
    }

    private LocalDate normalizeInitialDate(LocalDate expected, LocalDate initialDate) {
        LocalDate actual = initialDate == null ? expected : initialDate;
        if (!expected.equals(actual)) {
            throw new BusinessException(2216, "期初日期必须等于启用期间开始日期 " + expected, HttpStatus.BAD_REQUEST);
        }
        return expected;
    }

    private void validateSubject(AccountingSubjectResponse subject) {
        if (!subject.leaf()) {
            throw new BusinessException(2201, "非末级科目不能录入期初余额", HttpStatus.BAD_REQUEST);
        }
        if (!subject.enabled()) {
            throw new BusinessException(2202, "已停用科目不能录入期初余额", HttpStatus.BAD_REQUEST);
        }
    }

    private InitialBalanceRowResponse row(
        AccountingSubjectResponse subject,
        List<AccountingSubjectResponse> subjects,
        InitialBalanceRecord stored,
        String periodId
    ) {
        BigDecimal debitAmount = stored == null ? ZERO : stored.debitAmount();
        BigDecimal creditAmount = stored == null ? ZERO : stored.creditAmount();
        List<InitialBalanceDetailResponse> details = stored == null || stored.details() == null
            ? List.of()
            : stored.details().stream().map(InitialBalanceDetailRecord::toResponse).toList();
        if (!subject.leaf()) {
            debitAmount = descendants(subject, subjects).stream()
                    .map(child -> repository.find(subject.tenantCode(), subject.year(), periodId, child.subjectCode())
                    .map(InitialBalanceRecord::debitAmount)
                    .orElse(ZERO))
                .reduce(ZERO, BigDecimal::add);
            creditAmount = descendants(subject, subjects).stream()
                    .map(child -> repository.find(subject.tenantCode(), subject.year(), periodId, child.subjectCode())
                    .map(InitialBalanceRecord::creditAmount)
                    .orElse(ZERO))
                .reduce(ZERO, BigDecimal::add);
        }
        return new InitialBalanceRowResponse(
            subject.tenantCode(),
            subject.year(),
            subject.subjectCode(),
            subject.subjectName(),
            subject.parentCode(),
            subject.category(),
            subject.direction(),
            subject.level(),
            subject.enabled(),
            subject.leaf(),
            subject.leaf() && subject.enabled() && !repository.isSealed(subject.tenantCode(), subject.year()),
            debitAmount,
            creditAmount,
            details.isEmpty() ? "无" : "已拆分",
            stored == null ? null : stored.initialDate(),
            stored == null ? "" : stored.remark(),
            details,
            stored == null ? normalizedDirection(subject.direction()) : storedBalanceDirection(stored)
        );
    }

    private List<AccountingSubjectResponse> descendants(AccountingSubjectResponse subject, List<AccountingSubjectResponse> subjects) {
        String prefix = subject.subjectCode();
        return subjects.stream()
            .filter(candidate -> candidate.leaf() && candidate.subjectCode().startsWith(prefix) && !candidate.subjectCode().equals(prefix))
            .toList();
    }

    private boolean matches(InitialBalanceRowResponse row, String category, String keyword, String auxiliaryStatus) {
        if (category != null && !category.isBlank() && !row.category().equals(category)) {
            return false;
        }
        if (keyword != null && !keyword.isBlank()) {
            String value = keyword.trim();
            if (!row.subjectCode().contains(value) && !row.subjectName().contains(value)) {
                return false;
            }
        }
        return auxiliaryStatus == null || auxiliaryStatus.isBlank() || row.auxiliaryStatus().equals(auxiliaryStatus);
    }

    private List<InitialBalanceDetailRecord> details(List<InitialBalanceDetailRequest> requests) {
        if (requests == null || requests.isEmpty()) {
            return List.of();
        }
        List<InitialBalanceDetailRecord> details = new ArrayList<>();
        for (InitialBalanceDetailRequest request : requests) {
            if (request.dimensionName() == null || request.dimensionName().isBlank()
                || request.dimensionValue() == null || request.dimensionValue().isBlank()) {
                throw new BusinessException(2204, "辅助核算明细必须填写维度和值", HttpStatus.BAD_REQUEST);
            }
            details.add(new InitialBalanceDetailRecord(
                request.dimensionName().trim(),
                request.dimensionValue().trim(),
                balanceAmount(request.debitAmount(), 2203),
                balanceAmount(request.creditAmount(), 2203),
                request.remark() == null ? "" : request.remark().trim()
            ));
        }
        return details;
    }

    private void validateDetails(BigDecimal debitAmount, BigDecimal creditAmount, List<InitialBalanceDetailRecord> details) {
        if (details == null || details.isEmpty()) {
            return;
        }
        BigDecimal detailDebit = details.stream().map(InitialBalanceDetailRecord::debitAmount).reduce(ZERO, BigDecimal::add);
        BigDecimal detailCredit = details.stream().map(InitialBalanceDetailRecord::creditAmount).reduce(ZERO, BigDecimal::add);
        if (detailDebit.compareTo(debitAmount) != 0 || detailCredit.compareTo(creditAmount) != 0) {
            throw new BusinessException(2205, "辅助核算明细合计必须等于科目期初余额", HttpStatus.BAD_REQUEST);
        }
    }

    private void validateRequiredAuxiliaryDetails(
        AccountingSubjectResponse subject,
        String tenantCode,
        List<InitialBalanceDetailRecord> details
    ) {
        List<AuxiliaryRuleResponse> requiredRules = auxiliaryService.rules(tenantCode).stream()
            .filter(rule -> "启用".equals(rule.status()))
            .filter(rule -> rule.required() != null && rule.required().contains("必"))
            .filter(rule -> rule.applicableBusinesses() != null && rule.applicableBusinesses().contains("期初"))
            .filter(rule -> matchesSubjectScope(rule.subjectScope(), subject))
            .toList();
        if (requiredRules.isEmpty()) {
            return;
        }
        if (details.isEmpty()) {
            throw new BusinessException(2206, "该科目必须填写辅助核算明细", HttpStatus.BAD_REQUEST);
        }
        for (AuxiliaryRuleResponse rule : requiredRules) {
            for (String dimensionName : rule.dimTypes()) {
                boolean present = details.stream().anyMatch(detail -> dimensionName.equals(detail.dimensionName()));
                if (!present) {
                    throw new BusinessException(2207, "缺少必填辅助核算维度：" + dimensionName, HttpStatus.BAD_REQUEST);
                }
            }
        }
    }

    private boolean matchesSubjectScope(String subjectScope, AccountingSubjectResponse subject) {
        if (subjectScope == null || subjectScope.isBlank()) {
            return false;
        }
        String normalized = subjectScope.trim();
        return normalized.equals(subject.subjectCode())
            || normalized.equals(subject.subjectName())
            || normalized.equals(subject.category());
    }

    private InitialBalanceImportResult importRows(String tenantCode, int year, List<List<String>> rows) {
        List<InitialBalanceImportError> errors = new ArrayList<>();
        List<InitialBalanceRowResponse> importedRows = new ArrayList<>();
        for (int index = 1; index < rows.size(); index++) {
            List<String> row = rows.get(index);
            if (row.stream().allMatch(value -> value == null || value.isBlank())) {
                continue;
            }
            int rowNumber = index + 1;
            try {
                importedRows.add(importRowIsolated(tenantCode, year, row));
            } catch (DataAccessException | TransactionException exception) {
                throw exception;
            } catch (BusinessException exception) {
                errors.add(new InitialBalanceImportError(rowNumber, exception.getMessage()));
            } catch (IllegalStateException exception) {
                throw exception;
            } catch (RuntimeException exception) {
                errors.add(new InitialBalanceImportError(rowNumber, "导入行格式错误"));
            }
        }
        return new InitialBalanceImportResult(importedRows.size(), errors.size(), errors, importedRows);
    }

    private InitialBalanceRowResponse importRowIsolated(String tenantCode, int year, List<String> row) {
        if (routed()) {
            String subjectCode = value(row, 0);
            AtomicReference<TenantBusinessAuditWriter.FailureIntent> failureIntent = new AtomicReference<>();
            try {
                return importRowTransaction.execute(status -> executeBusinessWriteInCurrentTransaction(
                    tenantCode, year, AccountingBusinessAction.BALANCE_IMPORT, "import", "期初余额",
                    balanceAuditTarget(year, null, subjectCode), "导入期初余额", context -> importRowBusiness(context, row),
                    failureIntent));
            } catch (RuntimeException | Error failure) {
                appendFailureAfterRollback(failureIntent.get(), failure);
                throw failure;
            }
        }
        return importRowTransaction.execute(status -> {
            boolean lockHeldBefore = hasTenantYearLock(tenantCode, year);
            acquireTenantYearLock(tenantCode, year);
            try {
                return importRow(tenantCode, year, row);
            } finally {
                if (!lockHeldBefore) {
                    markTenantYearLockReleaseReady(tenantCode, year);
                }
            }
        });
    }

    private InitialBalanceRowResponse importRow(String tenantCode, int year, List<String> row) {
        String subjectCode = value(row, 0);
        String direction = importedBalanceDirection(value(row, 1));
        LocalDate initialDate = value(row, 3).isBlank() ? enabledPeriodStartDate(tenantCode, year) : LocalDate.parse(value(row, 3));
        return saveLegacy(subjectCode, new InitialBalanceSaveRequest(tenantCode, year, null, null,
            initialDate, value(row, 4), List.of(), row.size() > 2 ? row.get(2) : ""), direction);
    }

    private InitialBalanceRowResponse importRowBusiness(BusinessWriteContext context, List<String> row) {
        String subjectCode = value(row, 0);
        context.subjectCode = subjectCode;
        EnabledAccountingPeriodResponse period = periodService.initialBalancePeriod(context.readScope, false).period();
        context.period = period;
        String direction = importedBalanceDirection(value(row, 1));
        LocalDate initialDate = value(row, 3).isBlank() ? period.startDate() : LocalDate.parse(value(row, 3));
        return saveBusiness(context, subjectCode, new InitialBalanceSaveRequest(context.tenantCode, context.year,
            null, null, initialDate, value(row, 4), List.of(), row.size() > 2 ? row.get(2) : ""), direction);
    }

    private String importedBalanceDirection(String value) {
        String direction = normalizedDirection(value);
        if (direction == null) throw new BusinessException(2214, "余额方向必须为借或贷", HttpStatus.BAD_REQUEST);
        return direction;
    }

    private List<List<String>> parseCsvRows(String content) {
        String[] lines = content.split("\\R", -1);
        List<List<String>> rows = new ArrayList<>();
        for (String line : lines) {
            if (line == null || line.isBlank()) {
                continue;
            }
            rows.add(parseCsvLine(line));
        }
        return rows;
    }

    private List<String> parseCsvLine(String line) {
        List<String> values = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (int index = 0; index < line.length(); index++) {
            char ch = line.charAt(index);
            if (ch == '"') {
                if (quoted && index + 1 < line.length() && line.charAt(index + 1) == '"') {
                    current.append('"');
                    index++;
                } else {
                    quoted = !quoted;
                }
            } else if (ch == ',' && !quoted) {
                values.add(current.toString().trim());
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        values.add(current.toString().trim());
        return values;
    }

    private String value(List<String> row, int index) {
        return index >= row.size() || row.get(index) == null ? "" : row.get(index).trim();
    }

    private String savedRemark(InitialBalanceSaveRequest request, InitialBalanceRecord existing) {
        if (request.remark() != null) return request.remark().trim();
        return (request.amount() != null || request.combinations() != null) && existing != null ? existing.remark() : "";
    }

    private String openingDirection(AccountingSubjectResponse subject, InitialBalanceRecord existing, String importedDirection) {
        String direction = importedDirection != null ? importedDirection
            : existing == null ? normalizedDirection(subject.direction()) : storedBalanceDirection(existing);
        if (direction == null) throw new IllegalArgumentException("无法核实期初余额方向");
        return direction;
    }

    private OpeningAmount openingAmountForSave(AccountingSubjectResponse subject, InitialBalanceRecord existing,
        InitialBalanceSaveRequest request, String importedDirection, List<InitialBalanceCombination> combinations) {
        if (combinations.isEmpty()) return openingAmount(subject, existing, request, importedDirection);
        if (importedDirection != null && !importedDirection.equals(existing.balanceDirection())) {
            throw new IllegalArgumentException("已按完整组合保存，导入行的余额方向必须与原期初一致");
        }
        BigDecimal total = balanceAmount(combinationTotal(combinations), 2203);
        String direction = openingDirection(subject, existing, importedDirection);
        boolean debitSide = "借".equals(direction);
        BigDecimal debit = debitSide ? total : ZERO;
        BigDecimal credit = debitSide ? ZERO : total;
        if (request.amount() == null && request.debitAmount() == null && request.creditAmount() == null) {
            return new OpeningAmount(direction, debit, credit, null);
        }
        var amount = openingAmount(subject, existing, request, importedDirection);
        if (amount.debit().compareTo(debit) != 0 || amount.credit().compareTo(credit) != 0) {
            throw new BusinessException(2205, "辅助核算组合合计必须等于科目期初余额", HttpStatus.BAD_REQUEST);
        }
        return amount;
    }

    private void markCombinationValuesUsed(BusinessWriteContext context, List<InitialBalanceCombination> combinations) {
        Set<String> marked = new HashSet<>();
        for (var combination : combinations) {
            for (var item : combination.items()) {
                if (!marked.add(item.valueId())) continue;
                long valueId = Long.parseLong(item.valueId());
                int changed = auxiliaryService.markBusinessValueUsed(context.writeScope, item.dimTypeId(),
                    item.valueCode(), valueId, "期初余额");
                if (changed != 1 && (changed != 0 || auxiliaryService.findBusinessValueById(context.readScope,
                    item.dimTypeId(), valueId).filter(value -> value.enabled() && item.valueCode().equals(value.valueCode())).isEmpty())) {
                    throw new TenantLifecycleFenceException("期初辅助值使用引用未确认");
                }
            }
        }
    }

    private OpeningAmount openingAmount(AccountingSubjectResponse subject, InitialBalanceRecord existing,
        InitialBalanceSaveRequest request, String importedDirection) {
        String direction = openingDirection(subject, existing, importedDirection);
        boolean debitSide = "借".equals(direction);
        if (request.amount() != null) {
            if (request.debitAmount() != null || request.creditAmount() != null) {
                throw new IllegalArgumentException("期初金额与旧借贷金额不能同时填写");
            }
            String text = request.amount();
            if (text.isBlank()) throw new IllegalArgumentException("请输入期初金额");
            if (importedDirection == null && !text.trim().matches("-?[0-9]+(?:\\.[0-9]+)?")) {
                throw new IllegalArgumentException("请输入十进制期初金额");
            }
            BigDecimal parsed;
            try {
                parsed = new BigDecimal(text.trim());
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException("请输入十进制期初金额");
            }
            BigDecimal amount = balanceAmount(parsed, importedDirection == null ? 2203 : 2213);
            return new OpeningAmount(direction, debitSide ? amount : ZERO, debitSide ? ZERO : amount, text);
        }
        if (request.debitAmount() == null && request.creditAmount() == null) {
            throw new IllegalArgumentException("请输入期初金额");
        }
        BigDecimal debit = balanceAmount(request.debitAmount(), 2203);
        BigDecimal credit = balanceAmount(request.creditAmount(), 2203);
        if ((debitSide ? credit : debit).signum() != 0) {
            throw new IllegalArgumentException("请按期初余额方向填写金额");
        }
        BigDecimal original = debitSide ? request.debitAmount() : request.creditAmount();
        String text = original == null ? null : original.toString();
        if (existing != null && existing.amountText() != null
            && debit.compareTo(existing.debitAmount()) == 0 && credit.compareTo(existing.creditAmount()) == 0) {
            text = existing.amountText();
        }
        return new OpeningAmount(direction, debit, credit, text);
    }

    private String normalizedDirection(String direction) {
        if (direction == null) return null;
        String value = direction.trim();
        if ("借".equals(value) || "debit".equalsIgnoreCase(value)) return "借";
        if ("贷".equals(value) || "credit".equalsIgnoreCase(value)) return "贷";
        return null;
    }

    private String storedBalanceDirection(InitialBalanceRecord record) {
        return storedBalanceDirection(record.balanceDirection(), record.debitAmount(), record.creditAmount());
    }

    private String storedBalanceDirection(String direction, BigDecimal debitAmount, BigDecimal creditAmount) {
        boolean debit = debitAmount != null && debitAmount.signum() != 0;
        boolean credit = creditAmount != null && creditAmount.signum() != 0;
        if (direction == null) {
            if (debitAmount == null || creditAmount == null || debit == credit) return null;
            return debit ? "借" : "贷";
        }
        if ("借".equals(direction) && !credit) return "借";
        if ("贷".equals(direction) && !debit) return "贷";
        throw new TenantLifecycleFenceException("期初实际余额方向与原金额不一致");
    }

    private record OpeningAmount(String direction, BigDecimal debit, BigDecimal credit, String text) {}

    private BigDecimal balanceAmount(BigDecimal amount, int negativeCode) {
        if (amount == null || amount.signum() == 0) return ZERO;
        if (amount.signum() < 0) throw new BusinessException(negativeCode, "期初金额不能为负数", HttpStatus.BAD_REQUEST);
        if (amount.compareTo(MAX_BALANCE_AMOUNT) > 0 || amount.stripTrailingZeros().scale() > 6) {
            throw new IllegalArgumentException("期初金额不能超过999999999999.999999，且最多保留六位有效小数");
        }
        return amount.setScale(Math.clamp(amount.scale(), 0, 6), RoundingMode.UNNECESSARY);
    }

    private boolean isExcel(String format) {
        return "xlsx".equalsIgnoreCase(format) || "excel".equalsIgnoreCase(format);
    }

    private void requireCsv(String format) {
        if (!"csv".equalsIgnoreCase(format)) {
            throw new BusinessException(2215, "当前仅支持 CSV 或 Excel", HttpStatus.BAD_REQUEST);
        }
    }

    private List<String> importHeaders() {
        return List.of("科目编码", "余额方向", "金额", "期初日期", "备注");
    }

    private List<String> exportHeaders() {
        return List.of("subjectCode", "subjectName", "debitAmount", "creditAmount", "initialDate", "remark");
    }

    private String csv(String value) {
        if (value == null) {
            return "";
        }
        String escaped = value.replace("\"", "\"\"");
        return escaped.contains(",") || escaped.contains("\n") || escaped.contains("\"") ? "\"" + escaped + "\"" : escaped;
    }

    private record VersionFacts(Map<String, AccountingSubjectResponse> subjects,
        List<AuxiliaryService.BusinessRule> rules) {
        Optional<Map<String, Dimension>> completeRequirements(AccountingSubjectResponse target) {
            return AuxiliaryService.resolveCompleteRequirements("期初", target, subjects.values(), rules);
        }
    }

    private record BusinessBalanceRead(InitialBalanceListResponse response, EnabledAccountingPeriodResponse period,
        List<AccountingSubjectResponse> subjects, Map<String, AccountingSubjectResponse> targets,
        Map<String, InitialBalanceRecord> records, InitialBalanceYearStateRow state, Map<String, VersionFacts> versions) {}

    private record BalanceAuditRecord(String subjectCode, String versionCode, BigDecimal debitAmount,
        BigDecimal creditAmount, LocalDate initialDate, String remark, List<InitialBalanceDetailRecord> details,
        String balanceDirection, String amountText, List<InitialBalanceCombination> combinations) {
        private static BalanceAuditRecord from(InitialBalanceRecord record) {
            return new BalanceAuditRecord(record.subjectCode(), record.versionCode(), record.debitAmount(),
                record.creditAmount(), record.initialDate(), record.remark(), record.details(),
                record.balanceDirection(), record.amountText(), record.combinations());
        }
    }

    private record BalanceSetAuditSnapshot(String tenantCode, int year, String periodId,
        List<BalanceAuditRecord> records, Integer sealed, Integer balanced) {}

    private record BalanceObjectAuditSnapshot(String tenantCode, int year, String periodId, String subjectCode,
        BalanceAuditRecord record, Integer sealed, Integer balanced) {}

    private record BalanceStateAuditSnapshot(String tenantCode, int year, Integer sealed, Integer balanced) {}

    private final class BusinessWriteContext {
        private final String tenantCode;
        private final int year;
        private final BusinessWriteRoute route;
        private final TenantBusinessAuditWriter.ActionFacts auditFacts;
        private TenantBusinessAuditWriter.Context audit;
        private boolean auditAttempted;
        private boolean noChange;
        private TrustedBusinessYearContext trustedYear;
        private AccountingBusinessReadScope readScope;
        private AccountingBusinessWriteScope writeScope;
        private InitialBalanceTrialScope trialScope;
        private EnabledAccountingPeriodResponse period;
        private InitialBalanceBookkeeping bookkeeping;
        private InitialBalanceYearStateRow originalState;
        private InitialBalanceRecord originalRecord;
        private String subjectCode;
        private String beforeSnapshot;
        private String afterSnapshot;
        private TenantBusinessAuditWriter.FlagAssignment proposedSealed = TenantBusinessAuditWriter.FlagAssignment.PRESERVE;
        private TenantBusinessAuditWriter.FlagAssignment proposedBalanced = TenantBusinessAuditWriter.FlagAssignment.NOT_QUERIED;
        private boolean recordsQueried;
        private boolean stateQueried;
        private boolean actionEstablished;

        private BusinessWriteContext(String tenantCode, int year, BusinessWriteRoute route,
            TenantBusinessAuditWriter.ActionFacts auditFacts) {
            this.tenantCode = tenantCode;
            this.year = year;
            this.route = route;
            this.auditFacts = auditFacts;
        }

        private TenantBusinessAuditWriter.Context startAudit() {
            if (!auditAttempted) {
                auditAttempted = true;
                audit = businessAuditWriter.begin(routes.currentHomeBusinessAuditAppend(route), auditFacts);
            }
            return audit;
        }

        private void beforeMutation() {
            if (noChange || auditAttempted) throw invalidBusinessWrite();
            startAudit();
        }

        private void completeWithoutChange() {
            if (auditAttempted || noChange) throw invalidBusinessWrite();
            noChange = true;
        }

        private void capture(BusinessBalanceRead read) {
            period = read.period();
            bookkeeping = read.response().bookkeeping();
            originalState = read.state();
            stateQueried = true;
            recordsQueried = true;
            if (subjectCode != null) originalRecord = read.records().get(subjectCode);
        }

        private void originalFlags(InitialBalanceYearStateRow state) {
            originalState = state;
            stateQueried = true;
        }

        private void proposedFlags(TenantBusinessAuditWriter.FlagAssignment sealed,
            TenantBusinessAuditWriter.FlagAssignment balanced) {
            proposedSealed = sealed;
            proposedBalanced = balanced;
        }

        private TenantBusinessAuditWriter.FailureFacts failureFacts(Throwable failure) {
            TenantBusinessAuditWriter.PeriodFacts periodFacts;
            if (subjectCode != null && period != null) {
                String versionCode = originalRecord == null
                    ? trustedYear == null ? null : trustedYear.getVersionCode()
                    : originalRecord.versionCode();
                periodFacts = versionCode == null || versionCode.isBlank()
                    ? new TenantBusinessAuditWriter.InitialBalanceYearFacts(year)
                    : new TenantBusinessAuditWriter.InitialBalancePeriodFacts(year, period.periodId(), subjectCode, versionCode);
            } else {
                periodFacts = new TenantBusinessAuditWriter.InitialBalanceYearFacts(year);
            }
            TenantBusinessAuditWriter.OriginalStateFacts originalFacts;
            boolean invalidYearState = stateQueried && originalState != null
                && (originalState.getYear() != year
                    || nullableFlag(originalState.getSealed()) == TenantBusinessAuditWriter.NullableFlagValue.INVALID
                    || nullableFlag(originalState.getBalanced()) == TenantBusinessAuditWriter.NullableFlagValue.INVALID);
            if (invalidYearState) {
                originalFacts = new TenantBusinessAuditWriter.InitialBalanceYearStateFacts(
                    nullableFlag(originalState.getSealed()), nullableFlag(originalState.getBalanced()));
            } else if (subjectCode != null) {
                originalFacts = originalRecord == null
                    ? new TenantBusinessAuditWriter.UnavailableOriginalStateFacts(recordsQueried
                        ? TenantBusinessAuditWriter.FactAvailability.ABSENT
                        : TenantBusinessAuditWriter.FactAvailability.NOT_QUERIED)
                    : new TenantBusinessAuditWriter.ExistingRowWithoutStatusFacts(originalRecord.versionCode());
            } else if (stateQueried && originalState != null) {
                originalFacts = new TenantBusinessAuditWriter.InitialBalanceYearStateFacts(
                    nullableFlag(originalState.getSealed()), nullableFlag(originalState.getBalanced()));
            } else {
                originalFacts = new TenantBusinessAuditWriter.UnavailableOriginalStateFacts(stateQueried
                    ? TenantBusinessAuditWriter.FactAvailability.ABSENT
                    : TenantBusinessAuditWriter.FactAvailability.NOT_QUERIED);
            }
            TenantBusinessAuditWriter.ProposedStateFacts proposedFacts =
                new TenantBusinessAuditWriter.InitialBalanceYearProposalFacts(proposedSealed, proposedBalanced);
            return new TenantBusinessAuditWriter.FailureFacts(periodFacts, originalFacts, proposedFacts,
                safeFailureCode(failure, actionEstablished));
        }
    }
}
