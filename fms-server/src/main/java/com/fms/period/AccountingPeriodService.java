package com.fms.period;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.audit.AuditService;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.common.exception.BusinessException;
import com.fms.report.FinancialReportPeriodGuard;
import com.fms.report.FinancialReportService.PeriodVoidArchivePlan;
import com.fms.subject.AccountingSubjectService;
import com.fms.tenant.AccountingStandard;
import com.fms.tenant.CarryForwardMethod;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantService;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.BusinessWriteRoute;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.InitialBalanceBookStartScope;
import com.fms.tenant.TenantTableRouteService.ExternalAccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessAction;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import com.fms.tenant.TenantTableRouteService.ExternalVoucherWriteScope;
import com.fms.tenant.TenantTableRouteService.ExternalVoucherPeriodReadScope;
import com.fms.tenant.TenantTableRouteService.ReportReadScope;
import com.fms.tenant.TenantTableRouteService.ReportWriteScope;
import com.fms.tenant.TenantTableRouteService.ScheduledTaskScope;
import com.fms.voucher.VoucherClosingCheckService;
import com.fms.voucher.PeriodCarryRuleVersionWriter;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class AccountingPeriodService {
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Set<String> ENABLED_REPORT_PERIOD_STATUSES = Set.of("进行中", "已结转", "已关账", "已结账");
    private static final ObjectMapper AUDIT_JSON = new ObjectMapper();
    private final AccountingPeriodRepository repository;
    private final AuditService auditService;
    private final VoucherClosingCheckService voucherClosingCheckService;
    private final FinancialReportPeriodGuard financialReportPeriodGuard;
    private final ApplicationEventPublisher eventPublisher;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final AccountingPeriodMapper businessMapper;
    private final AccountingSubjectService subjectService;
    private final TenantTableRouteService tableRoutes;
    private final AccountingPeriodCloseCommandMapper closeCommands;
    private final TenantBusinessAuditWriter periodAudit;
    private final com.fms.notice.NoticeInternalPersistenceService closeNotices;
    private final PeriodCarryRuleVersionWriter carryRuleVersions;

    public AccountingPeriodService(
        AccountingPeriodRepository repository,
        AuditService auditService,
        VoucherClosingCheckService voucherClosingCheckService,
        FinancialReportPeriodGuard financialReportPeriodGuard,
        ApplicationEventPublisher eventPublisher
    ) {
        this(
            repository,
            auditService,
            voucherClosingCheckService,
            financialReportPeriodGuard,
            eventPublisher,
            null,
            null,
            null,
            null
        );
    }

    public AccountingPeriodService(
        AccountingPeriodRepository repository,
        AuditService auditService,
        VoucherClosingCheckService voucherClosingCheckService,
        FinancialReportPeriodGuard financialReportPeriodGuard,
        ApplicationEventPublisher eventPublisher,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this(repository, auditService, voucherClosingCheckService, financialReportPeriodGuard,
            eventPublisher, lifecycleWriteGuard, null, null, null);
    }

    public AccountingPeriodService(
        AccountingPeriodRepository repository,
        AuditService auditService,
        VoucherClosingCheckService voucherClosingCheckService,
        FinancialReportPeriodGuard financialReportPeriodGuard,
        ApplicationEventPublisher eventPublisher,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        AccountingPeriodMapper businessMapper,
        AccountingSubjectService subjectService
    ) {
        this(repository, auditService, voucherClosingCheckService, financialReportPeriodGuard,
            eventPublisher, lifecycleWriteGuard, businessMapper, subjectService, null);
    }

    public AccountingPeriodService(
        AccountingPeriodRepository repository, AuditService auditService,
        VoucherClosingCheckService voucherClosingCheckService, FinancialReportPeriodGuard financialReportPeriodGuard,
        ApplicationEventPublisher eventPublisher, TenantLifecycleWriteGuard lifecycleWriteGuard,
        AccountingPeriodMapper businessMapper, AccountingSubjectService subjectService, TenantTableRouteService tableRoutes
    ) {
        this(repository,auditService,voucherClosingCheckService,financialReportPeriodGuard,eventPublisher,
            lifecycleWriteGuard,businessMapper,subjectService,tableRoutes,null,null,null);
    }

    public AccountingPeriodService(
        AccountingPeriodRepository repository, AuditService auditService,
        VoucherClosingCheckService voucherClosingCheckService, FinancialReportPeriodGuard financialReportPeriodGuard,
        ApplicationEventPublisher eventPublisher, TenantLifecycleWriteGuard lifecycleWriteGuard,
        AccountingPeriodMapper businessMapper, AccountingSubjectService subjectService, TenantTableRouteService tableRoutes,
        AccountingPeriodCloseCommandMapper closeCommands, TenantBusinessAuditWriter periodAudit,
        com.fms.notice.NoticeInternalPersistenceService closeNotices
    ) {
        this(repository, auditService, voucherClosingCheckService, financialReportPeriodGuard, eventPublisher,
            lifecycleWriteGuard, businessMapper, subjectService, tableRoutes, closeCommands, periodAudit, closeNotices, null);
    }

    @Autowired
    public AccountingPeriodService(
        AccountingPeriodRepository repository, AuditService auditService,
        VoucherClosingCheckService voucherClosingCheckService, FinancialReportPeriodGuard financialReportPeriodGuard,
        ApplicationEventPublisher eventPublisher, TenantLifecycleWriteGuard lifecycleWriteGuard,
        AccountingPeriodMapper businessMapper, AccountingSubjectService subjectService, TenantTableRouteService tableRoutes,
        AccountingPeriodCloseCommandMapper closeCommands, TenantBusinessAuditWriter periodAudit,
        com.fms.notice.NoticeInternalPersistenceService closeNotices, PeriodCarryRuleVersionWriter carryRuleVersions
    ) {
        this.repository = repository;
        this.auditService = auditService;
        this.voucherClosingCheckService = voucherClosingCheckService;
        this.financialReportPeriodGuard = financialReportPeriodGuard;
        this.eventPublisher = eventPublisher;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.businessMapper = businessMapper;
        this.subjectService = subjectService;
        this.tableRoutes = tableRoutes;
        this.closeCommands = closeCommands;
        this.periodAudit = periodAudit;
        this.closeNotices = closeNotices;
        this.carryRuleVersions = carryRuleVersions;
    }

    private PeriodSession readSession(String tenantCode, PeriodBusinessAction action) {
        if (tableRoutes == null) return new PeriodSession(tenantCode, null);
        requireFixedTableMapper();
        return new PeriodSession(tenantCode, tableRoutes.currentPeriodBusiness(tenantCode, action));
    }

    private PeriodSession readCurrentSession(PeriodBusinessAction action) {
        if (tableRoutes == null) return new PeriodSession(null, null);
        requireFixedTableMapper();
        String tenantCode = tableRoutes.currentView().getTenantCode();
        return readSession(tenantCode, action);
    }

    private PeriodSession writeSession(String requestedTenantCode, PeriodBusinessAction action, boolean exclusive) {
        if (tableRoutes == null) {
            guard(requestedTenantCode, exclusive);
            return new PeriodSession(requestedTenantCode, null, true);
        }
        requireFixedTableMapper();
        // Period write scopes only accept the first, exclusive lifecycle route. Even operations
        // whose legacy guard was shared must establish that parent before minting the scope.
        BusinessWriteRoute parent = tableRoutes.currentExclusiveWrite();
        String tenantCode = parent.getTenantCode();
        if (requestedTenantCode != null && !requestedTenantCode.equals(tenantCode)) {
            throw new BusinessException(2303, "会计期间不属于当前企业", HttpStatus.FORBIDDEN);
        }
        guard(tenantCode, exclusive);
        return new PeriodSession(tableRoutes.currentPeriodBusiness(parent, action), true);
    }

    private PeriodSession writeCurrentSession(PeriodBusinessAction action, boolean exclusive) {
        if (tableRoutes == null) return new PeriodSession(null, null, true, exclusive);
        requireFixedTableMapper();
        // See writeSession: a period write scope must be rooted in the exclusive route.
        BusinessWriteRoute parent = tableRoutes.currentExclusiveWrite();
        guard(parent.getTenantCode(), exclusive);
        return new PeriodSession(tableRoutes.currentPeriodBusiness(parent, action), true);
    }

    private void requireFixedTableMapper() {
        if (businessMapper == null) {
            throw new TenantLifecycleFenceException("会计期间固定表映射依赖未就绪");
        }
    }

    private AccountingPeriodRow periodRow(AccountingPeriodRecord source) {
        AccountingPeriodRow row = new AccountingPeriodRow();
        row.setId(source.id());
        row.setYear(source.year());
        row.setMonth(source.month());
        row.setPeriodName(source.periodName());
        row.setStartDate(source.startDate());
        row.setEndDate(source.endDate());
        row.setStatus(source.status());
        row.setCarriedRuleCount(source.carriedRuleCount());
        row.setEnabledRuleCount(source.enabledRuleCount());
        row.setDraftVoucherCount(source.draftVoucherCount());
        return row;
    }

    private CarryForwardRuleRow ruleRow(CarryForwardRuleRecord source) {
        CarryForwardRuleRow row = new CarryForwardRuleRow();
        row.setRuleCode(source.ruleCode());
        row.setRuleName(source.ruleName());
        row.setSourceScope(source.sourceScope());
        row.setTargetSubjectCode(source.targetSubjectCode());
        row.setDirection(source.direction());
        row.setFrequency(source.frequency());
        row.setEnabled(source.enabled());
        row.setSystemPreset(source.systemPreset());
        return row;
    }

    private AccountingPeriodRecord periodRecord(String tenantCode, AccountingPeriodRow row) {
        if (row == null) return null;
        return new AccountingPeriodRecord(row.getId(), tenantCode, row.getYear(), row.getMonth(), row.getPeriodName(),
            row.getStartDate(), row.getEndDate(), row.getStatus(), row.getCarriedRuleCount(),
            row.getEnabledRuleCount(), row.getDraftVoucherCount());
    }

    private CarryForwardRuleRecord ruleRecord(String tenantCode, CarryForwardRuleRow row) {
        if (row == null) return null;
        return new CarryForwardRuleRecord(row.getRuleCode(), tenantCode, row.getRuleName(), row.getSourceScope(),
            row.getTargetSubjectCode(), row.getDirection(), row.getFrequency(),
            Boolean.TRUE.equals(row.getEnabled()), Boolean.TRUE.equals(row.getSystemPreset()));
    }

    private final class PeriodSession implements AutoCloseable {
        private String tenantCode;
        private final PeriodBusinessScope scope;
        private boolean guarded;
        private final boolean guardOnFirstRecord;
        private final boolean exclusive;

        private PeriodSession(String tenantCode, PeriodBusinessScope scope) {
            this(tenantCode, scope, false, false, false);
        }

        private PeriodSession(String tenantCode, PeriodBusinessScope scope, boolean guarded) {
            this(tenantCode, scope, guarded, false, false);
        }

        private PeriodSession(String tenantCode, PeriodBusinessScope scope, boolean guardOnFirstRecord,
            boolean exclusive) {
            this(tenantCode, scope, false, guardOnFirstRecord, exclusive);
        }

        private PeriodSession(PeriodBusinessScope scope, boolean guarded) {
            this(scope.getTenantCode(), scope, guarded, false, false);
        }

        private PeriodSession(String tenantCode, PeriodBusinessScope scope, boolean guarded,
            boolean guardOnFirstRecord, boolean exclusive) {
            this.tenantCode = scope == null ? tenantCode : scope.getTenantCode();
            this.scope = scope;
            this.guarded = guarded;
            this.guardOnFirstRecord = guardOnFirstRecord;
            this.exclusive = exclusive;
        }

        private String tenantCode() {
            if (tenantCode == null) throw new TenantLifecycleFenceException("会计期间可信企业身份未绑定");
            return tenantCode;
        }

        private void bindTenant(String candidate) {
            if (candidate == null || candidate.isBlank()) {
                throw new TenantLifecycleFenceException("会计期间可信企业身份无效");
            }
            if (tenantCode != null && !tenantCode.equals(candidate)) {
                throw new TenantLifecycleFenceException("会计期间固定表作用域身份不匹配");
            }
            tenantCode = candidate;
            if (guardOnFirstRecord && !guarded) {
                guard(tenantCode, exclusive);
                guarded = true;
            }
        }

        private List<AccountingPeriodRecord> findByTenantAndYear(int year) {
            if (scope == null) return repository.findByTenantAndYear(tenantCode(), year);
            return businessMapper.findPeriodRowsByYear(scope, year).stream()
                .map(row -> periodRecord(tenantCode(), row)).toList();
        }

        private List<AccountingPeriodRecord> findByTenant() {
            if (scope == null) return repository.findByTenant(tenantCode());
            return businessMapper.findAllPeriodRows(scope).stream()
                .map(row -> periodRecord(tenantCode(), row)).toList();
        }

        private Optional<AccountingPeriodRecord> find(String id) {
            if (scope == null) {
                Optional<AccountingPeriodRecord> result = repository.find(id);
                if (guardOnFirstRecord && !guarded && result.isPresent()) {
                    String initialTenant = result.get().tenantCode();
                    bindTenant(initialTenant);
                    Optional<AccountingPeriodRecord> current = repository.find(id);
                    if (current.isPresent() && !initialTenant.equals(current.get().tenantCode())) {
                        throw new BusinessException(2303, "会计期间不属于当前企业", HttpStatus.FORBIDDEN);
                    }
                    return current;
                }
                result.ifPresent(record -> bindTenant(record.tenantCode()));
                return result;
            }
            return Optional.ofNullable(periodRecord(tenantCode(), businessMapper.findPeriodRow(scope, id)));
        }

        private AccountingPeriodRecord updateAndReadPeriod(AccountingPeriodRecord expected) {
            bindTenant(expected.tenantCode());
            if (scope == null) return repository.save(expected);
            Long observed = businessMapper.lockPeriodVersion(scope, expected.id());
            if (observed == null || observed <= 0 || observed == Long.MAX_VALUE
                || businessMapper.updatePeriodRow(scope, periodRow(expected), observed) != 1
                || !Long.valueOf(observed + 1).equals(businessMapper.lockPeriodVersion(scope, expected.id()))) {
                throw invalidPeriodWrite();
            }
            AccountingPeriodRecord written = requireWrittenPeriod(expected);
            advanceObligationRevision();
            return written;
        }

        private AccountingPeriodRecord insertAndReadPeriod(AccountingPeriodRecord expected) {
            bindTenant(expected.tenantCode());
            requireWritablePeriodYear(expected.year());
            if (scope == null) return repository.save(expected);
            if (businessMapper.insertPeriodRow(scope, periodRow(expected)) != 1) throw invalidPeriodWrite();
            AccountingPeriodRecord written = requireWrittenPeriod(expected);
            advanceObligationRevision();
            return written;
        }

        private AccountingPeriodRecord requireWrittenPeriod(AccountingPeriodRecord expected) {
            AccountingPeriodRecord written = find(expected.id()).orElseThrow(AccountingPeriodService::invalidPeriodWrite);
            if (!expected.equals(written)) throw invalidPeriodWrite();
            return written;
        }

        private Optional<String> findEnabledPeriodId(int year) {
            if (scope == null) return repository.findEnabledPeriodId(tenantCode(), year);
            EnabledAccountingPeriodRow row = businessMapper.findPeriodEnabledRow(scope, year);
            return Optional.ofNullable(row == null ? null : row.getPeriodId());
        }

        private void saveEnabledPeriodId(int year, String periodId) {
            if (scope == null) {
                repository.saveEnabledPeriodId(tenantCode(), year, periodId);
                return;
            }
            EnabledAccountingPeriodRow previous = businessMapper.findPeriodEnabledRow(scope, year);
            if (previous != null && periodId.equals(previous.getPeriodId())) return;
            EnabledAccountingPeriodRow row = new EnabledAccountingPeriodRow();
            row.setYear(year);
            row.setPeriodId(periodId);
            int affected = previous == null
                ? businessMapper.insertPeriodEnabledRow(scope, row) : businessMapper.updatePeriodEnabledRow(scope, row);
            if (affected != 1 || findEnabledPeriodId(year).filter(periodId::equals).isEmpty()) throw invalidPeriodWrite();
            advanceObligationRevision();
        }

        private List<CarryForwardRuleRecord> findRules() {
            if (scope == null) return repository.findRules(tenantCode());
            return businessMapper.findPeriodRuleRows(scope).stream()
                .map(row -> ruleRecord(tenantCode(), row)).toList();
        }

        private Optional<CarryForwardRuleRecord> findRule(String ruleCode) {
            if (scope == null) return repository.findRule(tenantCode(), ruleCode);
            return Optional.ofNullable(ruleRecord(tenantCode(), businessMapper.findPeriodRuleRow(scope, ruleCode)));
        }

        private String ruleNameForWrite(String original, CarryForwardRuleRecord before) {
            if (scope == null) return original.trim();
            if (before != null && original.equals(before.ruleName())) return original;
            if (carryRuleVersions == null) throw new TenantLifecycleFenceException("结转规则名称校验未就绪");
            // 在企业排他事务中核对原期间规则和07主档，两类写者共用同一名称范围。
            carryRuleVersions.requireAvailableName(scope, original, before == null ? null : before.ruleCode());
            return original;
        }

        private CarryForwardRuleRecord saveRule(CarryForwardRuleRecord record) {
            bindTenant(record.tenantCode());
            return repository.saveRule(record);
        }

        private CarryForwardRuleRecord saveRuleChange(String action, CarryForwardRuleRecord before,
            CarryForwardRuleRecord expected) {
            if (scope == null) return saveRule(expected);
            bindTenant(expected.tenantCode());
            if (expected.equals(before)) return before;
            var audit = beginRuleAudit(scope, action, expected.ruleCode());
            CarryForwardRuleRow row = ruleRow(expected);
            int affected = before == null ? businessMapper.insertPeriodRuleRow(scope, row)
                : businessMapper.updatePeriodRuleRow(scope, row);
            if (affected != 1) throw invalidRuleWrite();
            CarryForwardRuleRecord written = findRule(expected.ruleCode()).orElseThrow(AccountingPeriodService::invalidRuleWrite);
            if (!expected.equals(written)) throw invalidRuleWrite();
            advanceObligationRevision();
            audit.appendSuccess(ruleAuditSnapshot(before), ruleAuditSnapshot(written));
            return written;
        }

        private void deleteRule(CarryForwardRuleRecord before) {
            String ruleCode = before.ruleCode();
            if (scope == null) {
                repository.deleteRule(tenantCode(), ruleCode);
                return;
            }
            var audit = beginRuleAudit(scope, "删除结转规则", ruleCode);
            if (businessMapper.deletePeriodRuleRow(scope, ruleCode) != 1 || findRule(ruleCode).isPresent()) {
                throw invalidRuleWrite();
            }
            advanceObligationRevision();
            audit.appendSuccess(ruleAuditSnapshot(before), "{}");
        }

        private void advanceObligationRevision() {
            if (businessMapper.advancePeriodObligationRevision(scope) != 1) throw invalidPeriodWrite();
        }

        @Override
        public void close() {
            if (scope != null) scope.close();
        }
    }

    public AccountingPeriodListResponse list(String tenantCode, int year, String status) {
        try (PeriodSession session = readSession(tenantCode, PeriodBusinessAction.VIEW)) {
            requireAccountingYear(year);
            YearMonth current = YearMonth.now(BUSINESS_ZONE);
            List<AccountingPeriodResponse> periods = session.findByTenantAndYear(year).stream()
                .filter(period -> status == null || status.isBlank() || period.status().equals(status))
                .map(period -> toResponse(session, period, List.of(), current))
                .toList();
            return new AccountingPeriodListResponse(session.tenantCode(), year, periods);
        }
    }

    public AccountingPeriodListResponse list(AssetBusinessScope scope, int year, String status) {
        if (scope == null) throw new TenantLifecycleFenceException("资产期间固定读取作用域无效");
        requireFixedTableMapper();
        requireAccountingYear(year);
        String tenantCode = scope.getTenantCode();
        List<AccountingPeriodResponse> periods = businessMapper.findAssetBusinessPeriods(scope, year).stream()
            .filter(period -> status == null || status.isBlank() || status.equals(period.getStatus()))
            .map(period -> toAssetBusinessResponse(tenantCode, period))
            .toList();
        return new AccountingPeriodListResponse(tenantCode, year, periods);
    }

    public AccountingPeriodListResponse initializeTenant(String tenantCode, int year, CarryForwardMethod carryForwardMethod) {
        if (tableRoutes != null) {
            throw new TenantLifecycleFenceException("生产期间初始化必须使用企业创建ProvisioningContext");
        }
        requireWritablePeriodYear(year);
        ensureRules(tenantCode, carryForwardMethod);
        ensureYearPeriods(tenantCode, year);
        repository.findEnabledPeriodId(tenantCode, year).orElseGet(() -> {
            String first = repository.findByTenantAndYear(tenantCode, year).stream()
                .findFirst()
                .orElseThrow(() -> new BusinessException(2302, "会计期间不存在", HttpStatus.NOT_FOUND))
                .id();
            repository.saveEnabledPeriodId(tenantCode, year, first);
            return first;
        });
        alignPeriodsWithEnabled(tenantCode, year);
        return new AccountingPeriodListResponse(
            tenantCode,
            year,
            repository.findByTenantAndYear(tenantCode, year).stream()
                .map(period -> toResponse(period, List.of()))
                .toList()
        );
    }

    /** Tenant creation is the only caller allowed to initialize the first period set. */
    public AccountingPeriodListResponse initializeTenantForProvisioning(
        TenantService.ProvisioningContext provisioningContext, CarryForwardMethod carryForwardMethod,
        AccountingStandard accountingStandard
    ) {
        requireProvisioningContext(provisioningContext);
        if (businessMapper == null || carryForwardMethod == null || accountingStandard == null) {
            throw new TenantLifecycleFenceException("企业创建期间初始化依赖未就绪");
        }
        String tenantCode = provisioningContext.tenantCode();
        provisioningContext.requireTenantCode(tenantCode);
        YearMonth frozenMonth = provisioningContext.getFrozenBusinessYearMonth();
        int year = frozenMonth.getYear();
        requireWritablePeriodYear(year);
        int month = frozenMonth.getMonthValue();
        // 起始月的适用数从本次实际采用的结转规则计算，避免把平台默认值当作已写入的企业版本。
        List<CarryForwardRuleRow> rules = businessMapper.findProvisioningRules(provisioningContext);
        if (rules.size() != provisioningContext.getLockedCarryForwardSources().size()) {
            throw new TenantLifecycleFenceException("企业创建期间规则读回数量不完整");
        }

        int enabledRuleCount = applicableProvisioningRules(rules, month);
        AccountingPeriodRecord expected = new AccountingPeriodRecord(id(tenantCode, year, month), tenantCode, year, month,
            year + "年" + month + "月", frozenMonth.atDay(1), frozenMonth.atEndOfMonth(), "进行中",
            0, enabledRuleCount, 0);
        AccountingPeriodRow prepared = periodRow(expected);
        prepared.setCloseEpoch(0L);
        if (businessMapper.insertProvisioningPeriods(provisioningContext, List.of(prepared)) != 1) {
            throw new TenantLifecycleFenceException("企业创建明细账起始期间写入未确认");
        }
        AccountingPeriodRecord persisted = periodRecord(tenantCode,
            businessMapper.findProvisioningPeriodByMonth(provisioningContext, year, month));
        if (!expected.equals(persisted)) {
            throw new TenantLifecycleFenceException("企业创建明细账起始期间读回不一致");
        }
        provisioningContext.requireTenantCode(tenantCode);
        return new AccountingPeriodListResponse(tenantCode, year, List.of(new AccountingPeriodResponse(
            persisted.id(), tenantCode, persisted.year(), persisted.month(), persisted.periodName(),
            persisted.startDate(), persisted.endDate(), persisted.status(), frozenMonth.equals(YearMonth.now(BUSINESS_ZONE)),
            persisted.carriedRuleCount(), persisted.enabledRuleCount(), persisted.draftVoucherCount(), List.of())));
    }

    /** 在01补初始化的主事务中准备已冻结的明细首月，正式启用由06封存确认。 */
    public AccountingPeriodResponse prepareForManualInitialization(PeriodBusinessScope scope, YearMonth bookStart) {
        requireFixedTableMapper();
        if (scope == null || bookStart == null) {
            throw new TenantLifecycleFenceException("企业补初始化的明细账起始月未绑定");
        }
        scope.requireManualOpeningPeriod(bookStart);
        int year = bookStart.getYear();
        int month = bookStart.getMonthValue();
        requireWritablePeriodYear(year);
        // 借用01传入的排他写入作用域，期间及组件回执在同一生命周期锁内完成。
        PeriodSession session = new PeriodSession(scope, true);
        String tenantCode = session.tenantCode();
        AccountingPeriodRecord prepared = findNaturalMonth(session, bookStart).orElse(null);
        if (prepared == null) {
            prepared = session.insertAndReadPeriod(new AccountingPeriodRecord(
                id(tenantCode, year, month), tenantCode, year, month, year + "年" + month + "月",
                bookStart.atDay(1), bookStart.atEndOfMonth(), "进行中", 0,
                applicableRules(session, month).size(), 0));
        } else if (!"进行中".equals(prepared.status()) || prepared.periodName() == null
            || prepared.periodName().isBlank() || prepared.carriedRuleCount() != 0
            || prepared.enabledRuleCount() < 0 || prepared.draftVoucherCount() != 0) {
            throw new BusinessException(2301, "已存在的会计期间无法作为明细账起始月复用", HttpStatus.CONFLICT);
        }
        scope.requireManualOpeningPeriod(bookStart);
        return new AccountingPeriodResponse(prepared.id(), tenantCode, prepared.year(), prepared.month(),
            prepared.periodName(), prepared.startDate(), prepared.endDate(), prepared.status(),
            bookStart.equals(YearMonth.now(BUSINESS_ZONE)), prepared.carriedRuleCount(),
            prepared.enabledRuleCount(), prepared.draftVoucherCount(), List.of());
    }

    public static final class YearCreation {
        private final PeriodBusinessScope scope;
        private final PeriodBusinessAction action;
        private final int year;

        private YearCreation(PeriodBusinessScope scope, PeriodBusinessAction action, AccountingPeriodRecord firstPeriod) {
            scope.checkCurrentAction();
            if (!scope.getTenantCode().equals(firstPeriod.tenantCode()) || firstPeriod.year() < 1) {
                throw invalidPeriodWrite();
            }
            this.scope = scope;
            this.action = action;
            this.year = firstPeriod.year();
        }

        public PeriodBusinessScope scope() {
            scope.checkCurrentAction();
            return scope;
        }

        public int year() {
            scope.checkCurrentAction();
            return year;
        }

        public PeriodBusinessAction action() {
            scope.checkCurrentAction();
            return action;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingPeriodResponse create(AccountingPeriodCreateRequest request) {
        try (PeriodSession session = writeSession(request.tenantCode(), PeriodBusinessAction.MANAGE, false)) {
            String tenantCode = session.tenantCode();
            validateDates(request.year(), request.month(), request.startDate(), request.endDate());
            requireWritablePeriodYear(request.year());
            YearMonth month = YearMonth.of(request.year(), request.month());
            LocalDate startDate = month.atDay(1);
            LocalDate endDate = month.atEndOfMonth();
            if (!startDate.equals(request.startDate()) || !endDate.equals(request.endDate())) {
                throw new IllegalArgumentException("会计期间必须使用所选自然月的首日和末日");
            }
            String periodId = id(tenantCode, request.year(), request.month());
            if (findNaturalMonth(session, month).isPresent()) {
                throw new BusinessException(2301, "同年度同月份会计期间已存在", HttpStatus.CONFLICT);
            }
            List<AccountingPeriodRecord> existing = session.findByTenant();
            YearMonth next = nextManualPeriod(existing, month.getYear());
            if (!month.equals(next)) {
                throw new IllegalArgumentException("请按顺序创建下一个会计期间（" + next + "）");
            }
            for (AccountingPeriodRecord period : existing) {
                if (period.startDate() == null || period.endDate() == null || period.endDate().isBefore(period.startDate())) {
                    throw invalidPeriodWrite();
                }
                if (!period.startDate().isAfter(endDate) && !period.endDate().isBefore(startDate)) {
                    throw new IllegalArgumentException("新期间的自然月与现有期间重叠");
                }
            }
            boolean firstPeriodInYear = existing.stream().noneMatch(period -> period.year() == month.getYear());
            var expected = new AccountingPeriodRecord(
                periodId,
                tenantCode,
                request.year(),
                request.month(),
                request.periodName().trim(),
                startDate,
                endDate,
                "进行中",
                0,
                applicableRules(session, request.month()).size(),
                0
            );
            var audit = beginPeriodStatusAudit(session.scope, "新增会计期间", periodId, "新增会计期间");
            AccountingPeriodRecord saved = session.insertAndReadPeriod(expected);
            if (firstPeriodInYear && subjectService != null) {
                if (session.scope != null) {
                    subjectService.initializeTenantForFirstPeriodCreation(
                        new YearCreation(session.scope, PeriodBusinessAction.MANAGE, saved));
                } else {
                    subjectService.initializeTenant(tenantCode, request.year());
                }
            }
            AccountingPeriodResponse response = toResponse(session, saved, List.of());
            if (audit != null) audit.appendSuccess("{}", periodConfigurationFacts(saved).toString());
            return response;
        }
    }

    private YearMonth nextManualPeriod(List<AccountingPeriodRecord> existing, int requestedYear) {
        if (existing.isEmpty()) return YearMonth.of(requestedYear, 1);
        List<YearMonth> months = existing.stream()
            .map(period -> YearMonth.of(period.year(), period.month())).sorted().toList();
        YearMonth next = months.getFirst();
        for (YearMonth month : months) {
            if (month.isAfter(next)) break;
            if (month.isBefore(next)) throw invalidPeriodWrite();
            next = next.plusMonths(1);
        }
        return next;
    }

    ScheduledCreation createScheduledPeriod(ScheduledTaskScope scheduled) {
        requireFixedTableMapper();
        YearMonth month = scheduled.getPeriod();
        try (PeriodSession session = new PeriodSession(tableRoutes.currentScheduledPeriodBackfill(scheduled), true)) {
            if (!businessMapper.hasRegisteredEnabledPeriodOnOrBefore(session.scope, month.getYear(), month.getMonthValue())) {
                return null;
            }
            if (findNaturalMonth(session, month).isPresent()) return null;
            String tenantCode = session.tenantCode();
            var saved = session.insertAndReadPeriod(new AccountingPeriodRecord(
                id(tenantCode, month.getYear(), month.getMonthValue()), tenantCode,
                month.getYear(), month.getMonthValue(), month.getYear() + "年" + month.getMonthValue() + "月",
                month.atDay(1), month.atEndOfMonth(), "进行中", 0,
                applicableRules(session, month.getMonthValue()).size(), 0
            ));
            return new ScheduledCreation(scheduled, saved);
        }
    }

    private Optional<AccountingPeriodRecord> findNaturalMonth(PeriodSession session, YearMonth month) {
        var matches = session.findByTenantAndYear(month.getYear()).stream()
            .filter(period -> period.month() == month.getMonthValue()).toList();
        if (matches.isEmpty()) return Optional.empty();
        var period = matches.getFirst();
        if (matches.size() != 1 || period.id() == null || period.id().isBlank() || period.year() != month.getYear()
            || !month.atDay(1).equals(period.startDate()) || !month.atEndOfMonth().equals(period.endDate())) {
            throw new TenantLifecycleFenceException("会计期间自然月来源无法核实");
        }
        return Optional.of(period);
    }

    public static final class ScheduledCreation {
        private final ScheduledTaskScope scope;
        private final AccountingPeriodRecord period;
        private boolean claimed;

        private ScheduledCreation(ScheduledTaskScope scope, AccountingPeriodRecord period) {
            this.scope = scope;
            this.period = period;
        }

        public ObjectNode claimAuditFacts(ScheduledTaskScope currentScope) {
            if (currentScope != scope || claimed) throw new TenantLifecycleFenceException("定时补期审计来源无效");
            scope.checkCurrentAction();
            claimed = true;
            return periodConfigurationFacts(period).put("trigger", "MONTHLY_SCHEDULE");
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingPeriodResponse update(String id, AccountingPeriodUpdateRequest request) {
        try (PeriodSession session = writeSession(request.tenantCode(), PeriodBusinessAction.MANAGE, false)) {
            AccountingPeriodRecord current = period(session, id, session.tenantCode());
            ensureOpen(current);
            if (!"进行中".equals(current.status())) throw new IllegalArgumentException("只有进行中的期间可以修改名称");
            if (!Objects.equals(current.startDate(), request.startDate()) || !Objects.equals(current.endDate(), request.endDate())) {
                throw new IllegalArgumentException("修改会计期间名称时，起止日期必须保持原值");
            }
            var expected = current.withName(request.periodName().trim());
            if (session.scope != null && current.equals(expected)) return toResponse(session, current, List.of());
            var audit = beginPeriodStatusAudit(session.scope, "修改会计期间", current.id(), "修改会计期间");
            AccountingPeriodRecord saved = session.updateAndReadPeriod(expected);
            AccountingPeriodResponse response = toResponse(session, saved, List.of());
            if (audit != null) audit.appendSuccess(periodConfigurationFacts(current).toString(), periodConfigurationFacts(saved).toString());
            return response;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(String id, String tenantCode) {
        try (PeriodSession session = writeSession(tenantCode, PeriodBusinessAction.DELETE_PERIOD, true)) {
            AccountingPeriodRecord current = period(session, id, session.tenantCode());
            ensureOpen(current);
            boolean hasLaterPeriod = session.findByTenant().stream().anyMatch(existing ->
                existing.year() > current.year() || existing.year() == current.year() && existing.month() > current.month());
            if (hasLaterPeriod) {
                throw new BusinessException(2337, "只允许删除本企业最后一个会计期间", HttpStatus.CONFLICT);
            }
            boolean referenced;
            try {
                referenced = session.scope != null && businessMapper.hasRecordedPeriodReferences(session.scope, current.id(),
                    current.year(), current.month());
            } catch (DataAccessException unavailable) {
                throw unknownPeriodReferences();
            }
            if (referenced) {
                throw new BusinessException(2337, "会计期间存在业务或历史引用，不能删除", HttpStatus.CONFLICT);
            }
            throw unknownPeriodReferences();
        }
    }

    private static BusinessException unknownPeriodReferences() {
        return new BusinessException(2338, "尚不能确认会计期间的完整执行与迁移历史，不能删除", HttpStatus.SERVICE_UNAVAILABLE);
    }

    public ReportPeriodRangeResponse reportRange(String tenantCode, int year, String periodType, Integer month, Integer quarter) {
        if (year < 1 || year > 9999) {
            throw new BusinessException(2304, "报表年度必须为 1-9999", HttpStatus.BAD_REQUEST);
        }
        String type = periodType == null ? "month" : periodType.toLowerCase(Locale.ROOT);
        int start;
        int end;
        if ("quarter".equals(type)) {
            int q = quarter == null ? 1 : quarter;
            if (q < 1 || q > 4) {
                throw new BusinessException(2304, "季度必须为 1-4", HttpStatus.BAD_REQUEST);
            }
            start = (q - 1) * 3 + 1;
            end = start + 2;
        } else if ("half_year".equals(type) || "halfyear".equals(type)) {
            start = 1;
            end = 6;
        } else if ("year".equals(type)) {
            start = 1;
            end = 12;
        } else if ("month".equals(type)) {
            start = month == null ? 1 : month;
            if (start < 1 || start > 12) {
                throw new BusinessException(2304, "报表月份必须为 1-12", HttpStatus.BAD_REQUEST);
            }
            end = start;
        } else {
            throw new BusinessException(2304, "报表期间类型无效", HttpStatus.BAD_REQUEST);
        }
        try (PeriodSession session = readSession(tenantCode, PeriodBusinessAction.VIEW)) {
            var current = resolveReportMonths(session, year, start, end);
            if (!current.missingMonths().isEmpty()) {
                throw new BusinessException(2302, "报表所需会计期间不存在：" + year + "年" + current.missingMonths(),
                    HttpStatus.NOT_FOUND);
            }
            if (!current.disabledMonths().isEmpty()) {
                throw new BusinessException(2308, "报表所需会计期间未启用：" + year + "年" + current.disabledMonths(),
                    HttpStatus.BAD_REQUEST);
            }

            int priorYear = start == 1 ? year - 1 : year;
            int priorEnd = start == 1 ? 12 : start - 1;
            int priorStart = "year".equals(type) ? 1 : priorEnd;
            ReportPeriodRangeResponse.PreviousPeriod prior = null;
            String priorLabel = null;
            if (priorYear > 0) {
                var previous = resolveReportMonths(session, priorYear, priorStart, priorEnd);
                prior = new ReportPeriodRangeResponse.PreviousPeriod(priorYear, priorStart, priorEnd,
                    previous.complete() ? previous.periodIds() : List.of(), previous.missingMonths(), previous.disabledMonths());
                priorLabel = YearMonth.of(priorYear, priorStart).toString();
                if (priorStart != priorEnd) {
                    priorLabel += "~" + YearMonth.of(priorYear, priorEnd);
                }
            }
            return new ReportPeriodRangeResponse(session.tenantCode(), year, type, start, end,
                current.periods().stream().map(AccountingPeriodRecord::month).toList(),
                priorLabel, current.periodIds(),
                reportMonthSource(current.periods().getFirst()), reportMonthSource(current.periods().getLast()), prior);
        }
    }

    private ReportMonths resolveReportMonths(PeriodSession session, int year, int start, int end) {
        Map<Integer, AccountingPeriodRecord> byMonth = new HashMap<>();
        String enabledId = session.findEnabledPeriodId(year).orElse(null);
        Integer enabledMonth = null;
        for (AccountingPeriodRecord period : session.findByTenantAndYear(year)) {
            if (period == null || period.year() != year || period.month() < 1 || period.month() > 12
                || period.id() == null || period.id().isBlank() || byMonth.putIfAbsent(period.month(), period) != null) {
                throw new TenantLifecycleFenceException("报表会计期间身份无法核实");
            }
            if (period.id().equals(enabledId) && period.status() != null && ENABLED_REPORT_PERIOD_STATUSES.contains(period.status())) {
                enabledMonth = period.month();
            }
        }
        List<AccountingPeriodRecord> periods = new ArrayList<>();
        List<Integer> missingMonths = new ArrayList<>();
        List<Integer> disabledMonths = new ArrayList<>();
        for (int value = start; value <= end; value++) {
            AccountingPeriodRecord period = byMonth.get(value);
            if (period == null) {
                missingMonths.add(value);
            } else if (enabledMonth == null || value < enabledMonth || "停用".equals(period.status())) {
                disabledMonths.add(value);
            } else {
                YearMonth naturalMonth = YearMonth.of(year, value);
                if (period.status() == null || !ENABLED_REPORT_PERIOD_STATUSES.contains(period.status())) {
                    throw new TenantLifecycleFenceException("报表会计期间状态无法核实");
                }
                if (!naturalMonth.atDay(1).equals(period.startDate()) || !naturalMonth.atEndOfMonth().equals(period.endDate())) {
                    throw new TenantLifecycleFenceException("报表会计期间日期无法核实");
                }
                periods.add(period);
            }
        }
        return new ReportMonths(periods, List.copyOf(missingMonths), List.copyOf(disabledMonths));
    }

    private record ReportMonths(List<AccountingPeriodRecord> periods, List<Integer> missingMonths, List<Integer> disabledMonths) {
        private boolean complete() {
            return missingMonths.isEmpty() && disabledMonths.isEmpty();
        }

        private List<String> periodIds() {
            return periods.stream().map(AccountingPeriodRecord::id).toList();
        }
    }

    private static ReportPeriodRangeResponse.MonthSource reportMonthSource(AccountingPeriodRecord period) {
        return new ReportPeriodRangeResponse.MonthSource(period.id(), period.startDate(), period.endDate());
    }

    public EnabledAccountingPeriodResponse enabledPeriod(String tenantCode, int year) {
        try (PeriodSession session = readSession(tenantCode, PeriodBusinessAction.VIEW)) {
            requireAccountingYear(year);
            AccountingPeriodRecord period = enabledPeriodRecord(session, year);
            return toEnabledResponse(period, true, "");
        }
    }

    public record InitialBalanceBookkeeping(AccountingStandard accountingStandard, int bookStartFiscalYear,
        String bookStartPeriod, String migrationMode) {}

    public record InitialBalanceAnchor(InitialBalanceBookkeeping bookkeeping, EnabledAccountingPeriodResponse period) {}

    /** 首次建账的期初余额使用真实明细起始月。账簿和日常业务继续使用各自的启用期。 */
    public InitialBalanceAnchor initialBalancePeriod(AccountingBusinessReadScope scope, boolean sealed) {
        if (scope == null || businessMapper == null) {
            throw new TenantLifecycleFenceException("受控期初期间读取范围无效");
        }
        var bookkeeping = parseInitialBalanceBookkeeping(businessMapper.findInitialBalanceBookStart(scope));
        YearMonth bookStart = YearMonth.parse(bookkeeping.bookStartPeriod());
        if (scope.getYear() < bookStart.getYear()) {
            throw new BusinessException(2210, "请选择明细起始期间所在年度或之后的年度", HttpStatus.CONFLICT);
        }
        if (scope.getYear() > bookStart.getYear()) return new InitialBalanceAnchor(bookkeeping, enabledPeriod(scope));

        var period = businessMapper.findBusinessPeriodByMonth(scope, bookStart.getMonthValue());
        if (period == null) throw initialBalanceBookStartMissing();
        if (period.getId() == null || period.getId().isBlank() || period.getYear() != bookStart.getYear()
            || period.getMonth() != bookStart.getMonthValue() || !bookStart.atDay(1).equals(period.getStartDate())
            || !bookStart.atEndOfMonth().equals(period.getEndDate()) || period.getStatus() == null
            || !Set.of("进行中", "已结转", "已关账", "已结账", "停用").contains(period.getStatus())) {
            throw new TenantLifecycleFenceException("明细起始期间的身份或日期无法核实");
        }
        if (!sealed && !"进行中".equals(period.getStatus())) {
            throw new BusinessException(2210, "明细起始期间尚不可用，请在会计期间维护中核对", HttpStatus.CONFLICT);
        }
        return new InitialBalanceAnchor(bookkeeping, new EnabledAccountingPeriodResponse(scope.getTenantCode(),
            period.getYear(), period.getMonth(), period.getId(), bookkeeping.bookStartPeriod(), period.getStartDate(), period.getEndDate(),
            !sealed, sealed ? "期初余额已封存" : ""));
    }

    public InitialBalanceBookkeeping initialBalanceBookkeeping(InitialBalanceBookStartScope scope) {
        if (scope == null || businessMapper == null) throw initialBalanceBookStartMissing();
        return parseInitialBalanceBookkeeping(businessMapper.findInitialBalanceBookStart(scope));
    }

    /** 账簿只取建账来源的已登记四项。旧配置缺项时保留来源未知，继续读取有凭据的账簿区间。 */
    public InitialBalanceBookkeeping ledgerBookkeeping(AccountingBusinessReadScope scope) {
        if (scope == null || businessMapper == null || !scope.readsLedgerBookkeeping()) {
            throw new TenantLifecycleFenceException("账簿建账来源读取范围无效");
        }
        String source = businessMapper.findInitialBalanceBookStart(scope);
        try {
            return parseInitialBalanceBookkeeping(source);
        } catch (BusinessException invalid) {
            if (invalid.code() != 2210) throw invalid;
            return null;
        }
    }

    private static InitialBalanceBookkeeping parseInitialBalanceBookkeeping(String source) {
        if (source == null) throw initialBalanceBookStartMissing();
        final JsonNode config;
        try {
            config = AUDIT_JSON.readTree(source);
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw initialBalanceBookStartMissing();
        }
        if (config == null || !config.isObject()) throw initialBalanceBookStartMissing();
        String standard = config.path("accountingStandard").textValue();
        JsonNode fiscalYear = config.path("bookStartFiscalYear");
        String monthText = config.path("bookStartPeriod").textValue();
        String mode = config.path("migrationMode").textValue();
        if (standard == null || !Set.of("small", "enterprise").contains(standard)
            || !fiscalYear.isIntegralNumber() || !fiscalYear.canConvertToInt()
            || fiscalYear.intValue() < 1 || fiscalYear.intValue() > 9999
            || monthText == null || !monthText.matches("[1-9][0-9]{3}-(0[1-9]|1[0-2])")
            || mode == null || !Set.of("BALANCE_MIGRATION", "FULL_HISTORY").contains(mode)) {
            throw initialBalanceBookStartMissing();
        }
        return new InitialBalanceBookkeeping(AccountingStandard.valueOf(standard),
            fiscalYear.intValue(), monthText, mode);
    }

    private static BusinessException initialBalanceBookStartMissing() {
        return new BusinessException(2210, "建账资料或明细起始期间待核，请核对企业建账资料及会计期间", HttpStatus.CONFLICT);
    }

    /** Read only the enabled-period anchor carried by the trusted business scope. */
    public EnabledAccountingPeriodResponse enabledPeriod(AccountingBusinessReadScope scope) {
        if (scope == null || businessMapper == null) {
            throw new TenantLifecycleFenceException("受控会计期间读取范围无效");
        }
        AccountingPeriodRow period = businessMapper.findBusinessEnabledPeriod(scope);
        if (period == null || period.getId() == null || period.getId().isBlank()
            || period.getYear() != scope.getYear() || period.getMonth() < 1 || period.getMonth() > 12
            || period.getStartDate() == null || period.getEndDate() == null) {
            throw new BusinessException(2302, "会计期间不存在", HttpStatus.NOT_FOUND);
        }
        return new EnabledAccountingPeriodResponse(scope.getTenantCode(), period.getYear(), period.getMonth(),
            period.getId(), period.getYear() + "-" + String.format("%02d", period.getMonth()),
            period.getStartDate(), period.getEndDate(), true, "");
    }

    public record LedgerPeriod(String id, java.time.LocalDate startDate, java.time.LocalDate endDate) { }

    public record LedgerPeriodIdentity(String id, int year, int month, java.time.LocalDate startDate,
        java.time.LocalDate endDate, String status) { }

    /** 年度尚未解析时的09只读期间身份，不授予08管理或账务写入。 */
    public List<LedgerPeriodIdentity> ledgerPeriodIdentities(TenantTableRouteService.LedgerPeriodLookupScope scope,
        List<String> ids, Integer year, java.time.LocalDate date) {
        if (scope == null || businessMapper == null) throw new TenantLifecycleFenceException("账簿期间身份读取范围无效");
        var rows = businessMapper.findLedgerPeriodIdentities(scope, ids, year, date);
        if (rows == null) throw new TenantLifecycleFenceException("账簿期间身份来源无法核实");
        var seenIds = new java.util.HashSet<String>();
        var seenMonths = new java.util.HashSet<String>();
        var result = new java.util.ArrayList<LedgerPeriodIdentity>();
        for (var row : rows) {
            if (row == null || row.getId() == null || row.getId().isBlank() || row.getYear() < 1 || row.getYear() > 9999
                || row.getMonth() < 1 || row.getMonth() > 12 || !seenIds.add(row.getId())
                || !seenMonths.add(row.getYear() + ":" + row.getMonth()) || row.getStartDate() == null || row.getEndDate() == null
                || year != null && row.getYear() != year || ids != null && !ids.isEmpty() && !ids.contains(row.getId())
                || date != null && (date.isBefore(row.getStartDate()) || date.isAfter(row.getEndDate()))
                || row.getStatus() == null || !java.util.Set.of("进行中", "已结转", "已关账", "已结账", "停用").contains(row.getStatus())) {
                throw new BusinessException(409104, "账簿期间身份来源无法核实", HttpStatus.CONFLICT);
            }
            try { validateDates(row.getYear(), row.getMonth(), row.getStartDate(), row.getEndDate()); }
            catch (BusinessException invalid) { throw new BusinessException(409104, "账簿期间日期来源无法核实", HttpStatus.CONFLICT); }
            result.add(new LedgerPeriodIdentity(row.getId(), row.getYear(), row.getMonth(), row.getStartDate(), row.getEndDate(), row.getStatus()));
        }
        return List.copyOf(result);
    }

    /** 账簿只消费08持久化的年月和日期边界，停用期间不参与本期取数。 */
    public java.util.Map<Integer, LedgerPeriod> ledgerPeriods(AccountingBusinessReadScope scope) {
        if (scope == null || businessMapper == null) throw new TenantLifecycleFenceException("账簿会计期间读取范围无效");
        var rows = businessMapper.findLedgerPeriods(scope);
        if (rows == null) throw new TenantLifecycleFenceException("账簿会计期间来源无法核实");
        var seenMonths = new java.util.HashSet<Integer>();
        var seenIds = new java.util.HashSet<String>();
        var periods = new java.util.HashMap<Integer, LedgerPeriod>();
        for (var row : rows) {
            if (row == null || row.getYear() != scope.getYear() || row.getMonth() < 1 || row.getMonth() > 12
                || row.getId() == null || row.getId().isBlank() || !seenIds.add(row.getId()) || !seenMonths.add(row.getMonth())
                || row.getStartDate() == null || row.getEndDate() == null || row.getStatus() == null
                || !java.util.Set.of("进行中", "已结转", "已关账", "已结账", "停用").contains(row.getStatus())) {
                throw new TenantLifecycleFenceException("账簿会计期间来源无法核实");
            }
            validateDates(row.getYear(), row.getMonth(), row.getStartDate(), row.getEndDate());
            if (!"停用".equals(row.getStatus())) {
                periods.put(row.getMonth(), new LedgerPeriod(row.getId(), row.getStartDate(), row.getEndDate()));
            }
        }
        return java.util.Map.copyOf(periods);
    }

    public EnabledAccountingPeriodResponse enabledPeriod(ReportReadScope scope, int year) {
        if (scope == null || businessMapper == null) {
            throw new TenantLifecycleFenceException("报表会计期间读取范围无效");
        }
        return reportEnabledPeriod(scope.getTenantCode(), year, businessMapper.findReportEnabledPeriod(scope, year));
    }

    public EnabledAccountingPeriodResponse enabledPeriod(ReportWriteScope scope, int year) {
        if (scope == null || businessMapper == null) {
            throw new TenantLifecycleFenceException("报表写入事务内会计期间读取范围无效");
        }
        return reportEnabledPeriod(scope.getTenantCode(), year, businessMapper.findReportEnabledPeriod(scope, year));
    }

    private EnabledAccountingPeriodResponse reportEnabledPeriod(String tenantCode, int year,
        AccountingPeriodRow period) {
        if (period == null || period.getId() == null || period.getId().isBlank()
            || period.getYear() != year || period.getMonth() < 1 || period.getMonth() > 12
            || period.getStartDate() == null || period.getEndDate() == null) {
            throw new BusinessException(2302, "会计期间不存在", HttpStatus.NOT_FOUND);
        }
        return new EnabledAccountingPeriodResponse(tenantCode, period.getYear(), period.getMonth(),
            period.getId(), period.getYear() + "-" + String.format("%02d", period.getMonth()),
            period.getStartDate(), period.getEndDate(), true, "");
    }

    /** Read-only enabled-period anchor for a signature-filter-bound external accounting request. */
    public EnabledAccountingPeriodResponse enabledPeriod(ExternalAccountingBusinessReadScope scope) {
        if (scope == null || businessMapper == null) {
            throw new TenantLifecycleFenceException("外部会计期间读取范围无效");
        }
        AccountingPeriodRow period = businessMapper.findExternalEnabledPeriod(scope, scope.getYear());
        if (period == null || period.getId() == null || period.getId().isBlank()
            || period.getYear() != scope.getYear() || period.getMonth() < 1 || period.getMonth() > 12
            || period.getStartDate() == null || period.getEndDate() == null) {
            throw new BusinessException(2302, "会计期间不存在", HttpStatus.NOT_FOUND);
        }
        return new EnabledAccountingPeriodResponse(scope.getTenantCode(), period.getYear(), period.getMonth(),
            period.getId(), period.getYear() + "-" + String.format("%02d", period.getMonth()),
            period.getStartDate(), period.getEndDate(), true, "");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public EnabledAccountingPeriodResponse updateEnabledPeriod(String tenantCode, int year, int month) {
        requireAccountingYear(year);
        try (PeriodSession session = writeSession(tenantCode, PeriodBusinessAction.MANAGE, false)) {
            if (month < 1 || month > 12) {
                throw new BusinessException(2308, "启用月份必须为 1-12", HttpStatus.BAD_REQUEST);
            }
            if (session.scope != null && !businessMapper.hasRegisteredEnabledPeriodOnOrBefore(session.scope, year, 12)) {
                throw new BusinessException(2326, "请先在建账迁移中确认首次启用期间", HttpStatus.BAD_REQUEST);
            }
            String targetPeriodId = findNaturalMonth(session, YearMonth.of(year, month)).map(AccountingPeriodRecord::id)
                .orElseGet(() -> id(session.tenantCode(), year, month));
            String beforeEnabledId = session.scope == null ? null : session.findEnabledPeriodId(year).orElse(null);
            List<AccountingPeriodRecord> beforePeriods = session.scope == null ? List.of() : session.findByTenantAndYear(year);
            class EnablementAudit {
                private TenantBusinessAuditWriter.Context context;

                void beforeWrite() {
                    if (session.scope != null && context == null) {
                        context = beginPeriodStatusAudit(session.scope, "设置总账启用期间", targetPeriodId, "设置总账启用期间");
                    }
                }
            }
            var audit = new EnablementAudit();
            ensureYearPeriods(session, year, audit::beforeWrite);
            ensureNoDataBeforeEnabledMonth(session, year, month);
            AccountingPeriodRecord period = session.find(targetPeriodId)
                .orElseThrow(() -> new BusinessException(2302, "会计期间不存在", HttpStatus.NOT_FOUND));
            if ("已结账".equals(period.status())) {
                throw new BusinessException(2309, "已结账期间不能设置为启用期间", HttpStatus.BAD_REQUEST);
            }
            if (session.scope == null || !targetPeriodId.equals(beforeEnabledId)) {
                audit.beforeWrite();
                session.saveEnabledPeriodId(year, targetPeriodId);
            }
            alignPeriodsWithEnabled(session, year, audit::beforeWrite);
            period = session.find(targetPeriodId)
                .orElseThrow(() -> new BusinessException(2302, "会计期间不存在", HttpStatus.NOT_FOUND));
            EnabledAccountingPeriodResponse response = toEnabledResponse(period, true, "");
            if (audit.context != null) {
                String enabledId = session.findEnabledPeriodId(year).orElseThrow(AccountingPeriodService::invalidPeriodWrite);
                audit.context.appendSuccess(enabledPeriodAuditSnapshot(year, beforeEnabledId, beforePeriods),
                    enabledPeriodAuditSnapshot(year, enabledId, session.findByTenantAndYear(year)));
            }
            return response;
        }
    }

    public List<CarryForwardRuleResponse> rules(String tenantCode) {
        try (PeriodSession session = readSession(tenantCode, PeriodBusinessAction.RULE_VIEW)) {
            return session.findRules().stream().map(this::toRuleResponse).toList();
        }
    }

    public List<CarryForwardRuleResponse> rulesForProvisioning(TenantService.ProvisioningContext provisioningContext) {
        requireProvisioningContext(provisioningContext);
        if (businessMapper == null) {
            throw new TenantLifecycleFenceException("企业创建期间规则读取依赖未就绪");
        }
        String tenantCode = provisioningContext.tenantCode();
        provisioningContext.requireTenantCode(tenantCode);
        List<CarryForwardRuleResponse> rules = businessMapper.findProvisioningRules(provisioningContext).stream()
            .map(rule -> new CarryForwardRuleResponse(
                rule.getRuleCode(),
                tenantCode,
                rule.getRuleName(),
                rule.getSourceScope(),
                rule.getTargetSubjectCode(),
                rule.getDirection(),
                rule.getFrequency(),
                Boolean.TRUE.equals(rule.getEnabled()),
                Boolean.TRUE.equals(rule.getSystemPreset())
            ))
            .toList();
        if (rules.size() != 3) {
            throw new TenantLifecycleFenceException("企业创建结转规则读取数量异常");
        }
        provisioningContext.requireTenantCode(tenantCode);
        return rules;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CarryForwardRuleResponse createRule(CarryForwardRuleCreateRequest request) {
        try (PeriodSession session = writeSession(request.tenantCode(), PeriodBusinessAction.RULE, false)) {
            ensureRules(session);
            validateRuleFields(request.ruleName(), request.sourceScope(), request.targetSubjectCode(),
                request.direction(), request.frequency());
            String ruleCode = nextCustomRuleCode(session);
            CarryForwardRuleRecord saved = session.saveRuleChange("新增结转规则", null, new CarryForwardRuleRecord(
                ruleCode,
                session.tenantCode(),
                session.ruleNameForWrite(request.ruleName(), null),
                request.sourceScope().trim(),
                request.targetSubjectCode().trim(),
                request.direction().trim(),
                request.frequency().trim(),
                request.enabled(),
                false
            ));
            return toRuleResponse(saved);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CarryForwardRuleResponse updateRule(String tenantCode, String ruleCode, CarryForwardRuleUpdateRequest request) {
        try (PeriodSession session = writeSession(tenantCode, PeriodBusinessAction.RULE, false)) {
            ensureRules(session);
            CarryForwardRuleRecord rule = session.findRule(ruleCode)
                .orElseThrow(() -> new BusinessException(2311, "结转规则不存在", HttpStatus.NOT_FOUND));
            if (!session.tenantCode().equals(request.tenantCode())) {
                throw new BusinessException(2317, "结转规则不属于当前企业", HttpStatus.FORBIDDEN);
            }
            if (rule.systemPreset()) {
                throw new BusinessException(2318, "系统预置规则只允许启用或停用，不允许编辑核心字段", HttpStatus.BAD_REQUEST);
            }
            validateRuleFields(request.ruleName(), request.sourceScope(), request.targetSubjectCode(),
                request.direction(), request.frequency());
            CarryForwardRuleRecord saved = session.saveRuleChange("修改结转规则", rule, rule.withEditableFields(
                session.ruleNameForWrite(request.ruleName(), rule),
                request.sourceScope().trim(),
                request.targetSubjectCode().trim(),
                request.direction().trim(),
                request.frequency().trim(),
                request.enabled()
            ));
            return toRuleResponse(saved);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CarryForwardRuleResponse updateRuleStatus(String tenantCode, String ruleCode, boolean enabled) {
        try (PeriodSession session = writeSession(tenantCode, PeriodBusinessAction.RULE, false)) {
            ensureRules(session);
            CarryForwardRuleRecord rule = session.findRule(ruleCode)
                .orElseThrow(() -> new BusinessException(2311, "结转规则不存在", HttpStatus.NOT_FOUND));
            String action = enabled ? "启用结转规则" : "停用结转规则";
            return toRuleResponse(session.saveRuleChange(action, rule, rule.withEnabled(enabled)));
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteRule(String tenantCode, String ruleCode) {
        try (PeriodSession session = writeSession(tenantCode, PeriodBusinessAction.RULE, false)) {
            ensureRules(session);
            CarryForwardRuleRecord rule = session.findRule(ruleCode)
                .orElseThrow(() -> new BusinessException(2311, "结转规则不存在", HttpStatus.NOT_FOUND));
            if (rule.systemPreset()) {
                throw new BusinessException(2319, "系统预置结转规则不可删除", HttpStatus.BAD_REQUEST);
            }
            if (rule.enabled()) {
                throw new BusinessException(2320, "已启用规则需要先停用后删除", HttpStatus.BAD_REQUEST);
            }
            session.deleteRule(rule);
        }
    }

    public CarryForwardResultResponse simulateCarryForward(String periodId) {
        try (PeriodSession session = readCurrentSession(PeriodBusinessAction.CARRY_PREVIEW)) {
            AccountingPeriodRecord period = period(session, periodId, null);
            ensureActivePeriod(session, period);
            ensurePeriodNotAccountClosed(period, "已关账期间禁止执行结转预览");
            List<CarryForwardRuleRecord> rules = applicableRules(session, period.month());
            if (rules.isEmpty()) {
                throw new BusinessException(2335, "当前期间没有适用的启用结转规则，无需执行结转预览", HttpStatus.BAD_REQUEST);
            }
            List<CarryForwardEntryResponse> entries = carryForwardEntries(rules);
            return new CarryForwardResultResponse(period.id(), true, period.status(), 0, entries);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CarryForwardResultResponse carryForward(String periodId) {
        try (PeriodSession session = writeCurrentSession(PeriodBusinessAction.CARRY, false)) {
            AccountingPeriodRecord period = period(session, periodId, null);
            ensureActivePeriod(session, period);
            ensurePeriodNotAccountClosed(period, "已关账期间禁止执行期末结转");
            if ("已结账".equals(period.status())) {
                throw new BusinessException(2312, "已结账期间不能执行结转", HttpStatus.BAD_REQUEST);
            }
            if (session.scope != null) {
                var numberCheck = voucherClosingCheckService.numberContinuity(session.scope, period.year(), period.month());
                if (!numberCheck.passed()) throw new BusinessException(2313, "本期正式凭证编号不连续或存在待核实的占用", HttpStatus.CONFLICT);
            }
            List<CarryForwardRuleRecord> rules = applicableRules(session, period.month());
            if (rules.isEmpty()) {
                throw new BusinessException(2335, "当前期间没有适用的启用结转规则，无需执行期末结转", HttpStatus.BAD_REQUEST);
            }
            List<CarryForwardEntryResponse> entries = carryForwardEntries(rules);
            AccountingPeriodRecord saved = session.updateAndReadPeriod(
                period.withCarryForward(entries.size(), entries.size(), entries.size()));
            return new CarryForwardResultResponse(saved.id(), false, saved.status(), saved.draftVoucherCount(), entries);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingPeriodResponse cancelCarryForward(String periodId) {
        try (PeriodSession session = writeCurrentSession(PeriodBusinessAction.CARRY, false)) {
            AccountingPeriodRecord period = period(session, periodId, null);
            ensurePeriodNotAccountClosed(period, "已关账期间禁止撤销结转");
            if (!"已结转".equals(period.status())) {
                throw new BusinessException(2325, "只有已结转且未结账期间允许撤销结转", HttpStatus.BAD_REQUEST);
            }
            AccountingPeriodRecord saved = session.updateAndReadPeriod(period.resetCarryForward());
            return toResponse(session, saved, List.of(
                new PeriodImpactResponse("凭证管理", "本次期末结转生成的草稿凭证将撤销", "P3 接入真实凭证删除或作废处理")
            ));
        }
    }

    public ClosingCheckResponse closingCheck(String periodId) {
        try (PeriodSession session = readCurrentSession(PeriodBusinessAction.CLOSING_CHECK)) {
            return closingCheck(session, period(session, periodId, null), true);
        }
    }

    private ClosingCheckResponse closingCheck(PeriodSession session, AccountingPeriodRecord period) {
        return closingCheck(session, period, false);
    }

    private ClosingCheckResponse closingCheck(PeriodSession session, AccountingPeriodRecord period, boolean preliminary) {
        List<String> blocking = new ArrayList<>();
        List<ClosingCheckItemResponse> checkItems = new ArrayList<>();
        if ("停用".equals(period.status())) {
            addCheck(checkItems, blocking, "期间状态", "该期间早于总账启用期间，不能结账；如需启用，请先调整总账启用期间");
        } else if (!withinRegisteredEnablement(session, period)) {
            addCheck(checkItems, blocking, "期间状态", "该期间不在已登记的启用范围，不能结账");
        }
        if ("已结账".equals(period.status())) {
            addCheck(checkItems, blocking, "期间状态", "该期间已结账，无需重复结账");
        }
        periodOrderBlocking(session, period).forEach(message -> addCheck(checkItems, blocking, "期间顺序", message));
        if (period.month() == 12 && !isWritablePeriodYear(period.year() + 1)) {
            addCheck(checkItems, blocking, "次年会计期间", "次年1月超出会计期间可保存的日期范围（1000-01-01至9999-12-31）");
        }
        List<CarryForwardRuleRecord> rules = applicableRules(session, period.month());
        if (period.carriedRuleCount() < rules.size()) {
            List<String> names = rules.stream().map(CarryForwardRuleRecord::ruleName).toList();
            addCheck(checkItems, blocking, "结转规则", "以下结转规则未执行：" + String.join("、", names));
        } else {
            checkItems.add(new ClosingCheckItemResponse(
                "结转规则",
                "阻断项",
                true,
                rules.isEmpty() ? "当前期间无适用的启用结转规则" : "当前期间适用的启用结转规则已执行",
                List.of()
            ));
        }
        List<ClosingCheckItemResponse> voucherCheckItems = session.scope == null
            ? voucherClosingCheckService.check(period.tenantCode(), period.year(), period.month(), preliminary)
            : voucherClosingCheckService.check(session.scope, period.year(), period.month(), preliminary);
        checkItems.addAll(voucherCheckItems);
        voucherCheckItems.stream()
            .filter(item -> "阻断项".equals(item.level()))
            .filter(item -> !item.passed())
            .map(ClosingCheckItemResponse::message)
            .forEach(blocking::add);
        var warnings = voucherCheckItems.stream()
            .filter(item -> "提醒项".equals(item.level()) && !item.passed())
            .map(ClosingCheckItemResponse::message)
            .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        warnings.add("固定资产折旧、资金流水和财务报表影响将在 P4/P5 阶段接入真实检查");
        return new ClosingCheckResponse(period.id(), blocking.isEmpty(), checkItems, blocking, warnings);
    }

    private void addCheck(List<ClosingCheckItemResponse> checkItems, List<String> blocking, String itemName, String message) {
        checkItems.add(new ClosingCheckItemResponse(itemName, "阻断项", false, message, List.of()));
        blocking.add(message);
    }

    /** 原公共入口不能绕过已登记的结账命令；显式隔离的内存夹具保留原入口。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingPeriodResponse close(String periodId) {
        if(tableRoutes!=null)throw new TenantLifecycleFenceException("结账必须从原命令入口执行");
        try (PeriodSession session = writeCurrentSession(PeriodBusinessAction.CLOSE, true)) {
            AccountingPeriodRecord period = period(session, periodId, null);
            try {
                ensureActivePeriod(session, period);
                if (!"已关账".equals(period.status())) {
                    throw new BusinessException(2318, "只有已关账期间允许结账", HttpStatus.BAD_REQUEST);
                }
                if ("已结账".equals(period.status())) {
                    throw new BusinessException(2318, "该期间已结账，无需重复结账", HttpStatus.BAD_REQUEST);
                }
                ClosingCheckResponse check = closingCheck(session, period);
                if (!check.canClose()) {
                    throw new BusinessException(2313, String.join("；", check.blockingItems()), HttpStatus.BAD_REQUEST);
                }
                AccountingPeriodRecord saved = session.updateAndReadPeriod(period.withStatus("已结账"));
                var noticeIntent = session.scope == null ? null
                    : tableRoutes.issuePeriodClosedNoticeIntent(session.scope);
                eventPublisher.publishEvent(new AccountingPeriodClosedEvent(
                    saved.tenantCode(), saved.year(), saved.month(), noticeIntent));
                auditStatusChange("结账", period, saved, true, "");
                if (saved.month() == 12) {
                    createNextYearJanuary(session, saved.year());
                }
                return toResponse(session, saved, List.of());
            } catch (BusinessException exception) {
                auditStatusChange("结账", period, period, false, exception.getMessage());
                var noticeIntent = session.scope == null ? null
                    : tableRoutes.issuePeriodCloseFailedNoticeIntent(session.scope);
                eventPublisher.publishEvent(new AccountingPeriodCloseFailedEvent(
                    period.tenantCode(), period.year(), period.month(), exception.getMessage(), noticeIntent
                ));
                throw exception;
            }
        }
    }

    /** 原认证用户、企业和期间已核后持久登记本次命令，不推定其业务结果。 */
    public void beginCloseCommand(AccountingPeriodCloseCoordinator.Command command) {
        requireCloseDependencies();if(command==null)throw new TenantLifecycleFenceException("结账命令缺失");
        try(PeriodSession session=writeCurrentSession(PeriodBusinessAction.CLOSE,true)) {
            AccountingPeriodRecord current=period(session,command.periodId(),null);
            command.bind(session.scope,current);
            if(closeCommands.begin(session.scope,command.commandId(),command.periodBytes(),command.actor(),command.year(),command.month())!=1)
                throw new TenantLifecycleFenceException("结账命令登记未确认");
            command.requirePending(closeCommands.lock(session.scope,command.commandId()));command.markStarted();
        }
    }

    /** 真实期间结果、命令回执、同源通知及审计在此主事务共同提交。 */
    public AccountingPeriodResponse executeCloseCommand(AccountingPeriodCloseCoordinator.Command command,
            com.fms.wecom.WecomNoticeBindingService.PeriodPrepared prepared,
            com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive archive) {
        requireCloseDependencies();if(command==null)throw new TenantLifecycleFenceException("结账命令缺失");
        try(PeriodSession session=writeCurrentSession(PeriodBusinessAction.CLOSE,true);
                var channel=prepared==null?null:prepared.open(session.scope)) {
            AccountingPeriodRecord before=period(session,command.periodId(),null);
            command.requireBound(session.scope,before);command.requirePending(closeCommands.lock(session.scope,command.commandId()));
            command.beginOriginal(session.scope,before);
            String originalStatus = before.status();
            // 旧行的“停用”表示早于启用范围，仍沿原拒绝处理。
            if (!"停用".equals(originalStatus) && (originalStatus == null
                    || !List.of("进行中", "已结转", "已关账", "已结账").contains(originalStatus))) {
                throw new TenantLifecycleFenceException("原结账期间状态不可核");
            }
            try {
                ensureActivePeriod(session, before);
                if(!"已关账".equals(before.status()))throw new BusinessException(2318,"只有已关账期间允许结账",HttpStatus.BAD_REQUEST);
                ClosingCheckResponse check=closingCheck(session,before);
                if(!check.canClose())throw new BusinessException(2313,String.join("；",check.blockingItems()),HttpStatus.BAD_REQUEST);
            } catch(BusinessException failure) {
                if(failure.code()==2313 || failure.code()==2318 || failure.code()==2326)command.captureFailure(session.scope,before,failure);
                throw failure;
            }
            var audit = beginPeriodStatusAudit(session.scope, "结账", before.id(), "结账成功");
            AccountingPeriodRecord saved = session.updateAndReadPeriod(before.withStatus("已结账"));
            if (saved.month() == 12) {
                command.requireDecemberYearCreation(session.scope, saved);
                var firstPeriod = createNextYearJanuary(session, saved.year());
                if (subjectService == null) throw new TenantLifecycleFenceException("次年科目续用依赖不可用");
                subjectService.initializeTenantForFirstPeriodCreation(
                    new YearCreation(session.scope, PeriodBusinessAction.CLOSE, firstPeriod));
            }
            var noticeIntent=tableRoutes.issuePeriodClosedNoticeIntent(session.scope);
            eventPublisher.publishEvent(new AccountingPeriodClosedEvent(saved.tenantCode(), saved.year(), saved.month(), noticeIntent, true));
            AccountingPeriodResponse response=toResponse(session,saved,List.of());
            if(closeCommands.complete(session.scope,command.commandId(),"SUCCEEDED",null,null,null)!=1)
                throw new TenantLifecycleFenceException("结账成功回执未确认");
            try(var proof=command.issueResult(session.scope,closeCommands.lock(session.scope,command.commandId()),true)) {
                closeNotices.persistPeriodCloseResult(proof,channel);
                appendCloseCommandAudit(audit, proof, before, saved, null, archive);
            }
            return response;
        }
    }

    /** 原事务及其全部资源释放后，按同一命令记录已证明失败并与通知、审计共同提交。 */
    public void finishCloseFailure(AccountingPeriodCloseCoordinator.Command command,
            com.fms.wecom.WecomNoticeBindingService.PeriodPrepared prepared,
            com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive archive) {
        requireCloseDependencies();if(command==null)throw new TenantLifecycleFenceException("结账命令缺失");
        var failure=command.failure();
        try(PeriodSession session=writeCurrentSession(PeriodBusinessAction.CLOSE,true);
                var channel=prepared==null?null:prepared.open(session.scope)) {
            command.requireBound(session.scope,null);command.requirePending(closeCommands.lock(session.scope,command.commandId()));
            var audit = beginPeriodStatusAudit(session.scope, "结账", command.periodId(), "结账失败");
            if(closeCommands.complete(session.scope,command.commandId(),"FAILED",failure.cause().code(),failure.cause().getMessage(),failure.originalStatus())!=1)
                throw new TenantLifecycleFenceException("结账失败回执未确认");
            try(var proof=command.issueResult(session.scope,closeCommands.lock(session.scope,command.commandId()),false)) {
                closeNotices.persistPeriodCloseResult(proof,channel);
                appendCloseCommandAudit(audit, proof, null, null, failure, archive);
            }
        }
    }

    private void requireCloseDependencies() {
        if(tableRoutes==null || closeCommands==null || periodAudit==null || closeNotices==null)
            throw new TenantLifecycleFenceException("结账命令、通知或审计依赖不可用");
    }

    private TenantBusinessAuditWriter.Context beginRuleAudit(PeriodBusinessScope scope, String action, String ruleCode) {
        if (periodAudit == null) throw new TenantLifecycleFenceException("结转规则审计依赖不可用");
        return periodAudit.begin(tableRoutes.currentHomeBusinessAuditAppend(scope),
            new TenantBusinessAuditWriter.ActionFacts("08", action, "结转规则", ruleCode, action));
    }

    private static String ruleAuditSnapshot(CarryForwardRuleRecord rule) {
        if (rule == null) return "{}";
        return AUDIT_JSON.createObjectNode().put("ruleCode", rule.ruleCode()).put("ruleName", rule.ruleName())
            .put("sourceScope", rule.sourceScope()).put("targetSubjectCode", rule.targetSubjectCode())
            .put("direction", rule.direction()).put("frequency", rule.frequency()).put("enabled", rule.enabled())
            .put("systemPreset", rule.systemPreset()).toString();
    }

    private static TenantLifecycleFenceException invalidRuleWrite() {
        return new TenantLifecycleFenceException("结转规则写入与实际结果不一致");
    }

    private TenantBusinessAuditWriter.Context beginPeriodStatusAudit(PeriodBusinessScope scope, String action,
        String periodId, String summary) {
        if (scope == null) return null;
        if (periodAudit == null) throw new TenantLifecycleFenceException("期间状态审计依赖不可用");
        return periodAudit.begin(tableRoutes.currentHomeBusinessAuditAppend(scope),
            new TenantBusinessAuditWriter.ActionFacts("08", action, "会计期间", periodId, summary));
    }

    private static ObjectNode periodConfigurationFacts(AccountingPeriodRecord period) {
        return AUDIT_JSON.createObjectNode().put("periodId", period.id()).put("year", period.year())
            .put("month", period.month()).put("periodName", period.periodName())
            .put("startDate", Objects.toString(period.startDate(), null)).put("endDate", Objects.toString(period.endDate(), null))
            .put("status", period.status()).put("carriedRuleCount", period.carriedRuleCount())
            .put("enabledRuleCount", period.enabledRuleCount()).put("draftVoucherCount", period.draftVoucherCount());
    }

    private static String enabledPeriodAuditSnapshot(int year, String enabledId, List<AccountingPeriodRecord> periods) {
        var snapshot = AUDIT_JSON.createObjectNode().put("year", year).put("enabledPeriodId", enabledId);
        var periodFacts = snapshot.putArray("periods");
        periods.forEach(period -> periodFacts.add(periodConfigurationFacts(period)));
        return snapshot.toString();
    }

    private static void appendCloseCommandAudit(TenantBusinessAuditWriter.Context audit,
        AccountingPeriodCloseCoordinator.ResultProof proof, AccountingPeriodRecord before, AccountingPeriodRecord after,
        AccountingPeriodCloseCoordinator.Failure failure,
        com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive archive) {
        boolean success = proof.succeeded();
        if (success != (failure == null)) throw invalidPeriodWrite();
        String original = success ? before.status() : failure.originalStatus();
        String result = success ? after.status() : original;
        var beforeFacts = AUDIT_JSON.createObjectNode().put("periodId", proof.periodId()).put("status", original);
        var afterFacts = AUDIT_JSON.createObjectNode().put("periodId", proof.periodId()).put("status", result)
            .put("result", success ? "SUCCEEDED" : "FAILED").put("command", proof.eventKey());
        if (failure != null) afterFacts.put("failureCode", failure.cause().code());
        audit.appendPeriodCloseResult(proof, beforeFacts.toString(), afterFacts.toString(), archive);
    }

    private static TenantLifecycleFenceException invalidPeriodWrite() {
        return new TenantLifecycleFenceException("会计期间状态写入与实际结果不一致");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingPeriodResponse accountClose(String periodId) {
        try (PeriodSession session = writeCurrentSession(PeriodBusinessAction.CLOSE, false)) {
            AccountingPeriodRecord period = period(session, periodId, null);
            try {
                ensureActivePeriod(session, period);
                ClosingCheckResponse check = closingCheck(session, period);
                if (!check.canClose()) {
                    throw new BusinessException(2331, String.join("；", check.blockingItems()), HttpStatus.BAD_REQUEST);
                }
                boolean noApplicableCarryForward = applicableRules(session, period.month()).isEmpty();
                boolean allowDirectClose = "进行中".equals(period.status()) && noApplicableCarryForward;
                if (!"已结转".equals(period.status()) && !allowDirectClose) {
                    throw new BusinessException(2330, "只有已结转期间或无需结转的进行中期间允许关账", HttpStatus.BAD_REQUEST);
                }
                return changeCloseStatus(session, period, "已关账", "关账", List.of(), false, null);
            } catch (BusinessException exception) {
                if (session.scope == null) auditStatusChange("关账", period, period, false, exception.getMessage());
                throw exception;
            }
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingPeriodResponse cancelAccountClose(String periodId) {
        try (PeriodSession session = writeCurrentSession(PeriodBusinessAction.CLOSE, false)) {
            AccountingPeriodRecord period = period(session, periodId, null);
            try {
                ensureActivePeriod(session, period);
                if (!"已关账".equals(period.status())) {
                    throw new BusinessException(2332, "只有已关账且未结账期间允许取消关账", HttpStatus.BAD_REQUEST);
                }
                session.findByTenantAndYear(period.year()).stream()
                    .filter(item -> item.month() > period.month())
                    .filter(item -> "已关账".equals(item.status()) || "已结账".equals(item.status()))
                    .findFirst()
                    .ifPresent(item -> {
                        throw new BusinessException(2336, "后续期间" + item.periodName() + "已关账，请先取消后续期间关账", HttpStatus.BAD_REQUEST);
                    });
                String previousStatus = period.carriedRuleCount() > 0 ? "已结转" : "进行中";
                return changeCloseStatus(session, period, previousStatus, "取消关账", List.of(), false, null);
            } catch (BusinessException exception) {
                if (session.scope == null) auditStatusChange("取消关账", period, period, false, exception.getMessage());
                throw exception;
            }
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingPeriodResponse reverseClose(String periodId) {
        return reverseClose(periodId, null);
    }

    AccountingPeriodRecord prepareReverseClose(String periodId) {
        try (PeriodSession session = writeCurrentSession(PeriodBusinessAction.CLOSE, false)) {
            var current = period(session, periodId, null);
            requireReverseCloseAllowed(session, current);
            return current;
        }
    }

    public AccountingPeriodResponse reverseClose(String periodId, PeriodVoidArchivePlan reportArchive) {
        try (PeriodSession session = writeCurrentSession(PeriodBusinessAction.CLOSE, false)) {
            AccountingPeriodRecord period = period(session, periodId, null);
            try {
                requireReverseCloseAllowed(session, period);
                return changeCloseStatus(session, period, "已关账", "反结账", reverseCloseImpacts(), true, reportArchive);
            } catch (BusinessException exception) {
                if (session.scope == null) auditStatusChange("反结账", period, period, false, exception.getMessage());
                throw exception;
            }
        }
    }

    private void requireReverseCloseAllowed(PeriodSession session, AccountingPeriodRecord period) {
        if (!"已结账".equals(period.status())) {
            throw new BusinessException(2314, "只有已结账期间允许反结账", HttpStatus.BAD_REQUEST);
        }
        if (!latestClosed(session).id().equals(period.id())) {
            throw new BusinessException(2315, "只允许反结账最新已结账期间", HttpStatus.BAD_REQUEST);
        }
        financialReportPeriodGuard.ensureReverseCloseAllowed(session.scope, period.year(), period.month());
    }

    private AccountingPeriodResponse changeCloseStatus(PeriodSession session, AccountingPeriodRecord before,
        String status, String action, List<PeriodImpactResponse> impacts, boolean voidFormalReports,
        PeriodVoidArchivePlan reportArchive) {
        var audit = beginPeriodStatusAudit(session.scope, action, before.id(), action + "成功");
        AccountingPeriodRecord saved = session.updateAndReadPeriod(before.withStatus(status));
        if (voidFormalReports) {
            eventPublisher.publishEvent(new AccountingPeriodReverseClosedEvent(saved.tenantCode(), saved.year(), saved.month(), reportArchive));
        }
        AccountingPeriodResponse response = toResponse(session, saved, impacts);
        if (audit == null) {
            auditStatusChange(action, before, saved, true, "");
        } else {
            var beforeFacts = AUDIT_JSON.createObjectNode().put("periodId", before.id()).put("status", before.status());
            var afterFacts = AUDIT_JSON.createObjectNode().put("periodId", saved.id()).put("status", saved.status())
                .put("result", "SUCCEEDED");
            audit.appendSuccess(beforeFacts.toString(), afterFacts.toString());
        }
        return response;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void ensureAccountingMutationAllowed(String tenantCode, int year, int month, String actionName) {
        if (tableRoutes != null) {
            throw new TenantLifecycleFenceException("会计期间状态检查必须复用调用方的可信业务作用域");
        }
        guard(tenantCode);
        ensureYearPeriods(tenantCode, year);
        AccountingPeriodRecord period = repository.find(id(tenantCode, year, month))
            .orElseThrow(() -> new BusinessException(2302, "会计期间不存在", HttpStatus.NOT_FOUND));
        ensureAccountingMutationStatusAllowed(period.status(), actionName);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void ensureAccountingMutationAllowed(AssetBusinessScope scope, int year, int month, String actionName) {
        if (businessMapper == null) {
            throw new TenantLifecycleFenceException("企业期间固定读取依赖未就绪");
        }
        AccountingPeriodRow period = businessMapper.findAssetBusinessMutationPeriod(scope, year, month);
        if (period == null) {
            throw new BusinessException(2302, "会计期间不存在", HttpStatus.NOT_FOUND);
        }
        if (period.getStatus() == null) {
            throw new TenantLifecycleFenceException("企业会计期间与年度启用关系不一致");
        }
        ensureAccountingMutationStatusAllowed(period.getStatus(), actionName);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, noRollbackFor = BusinessException.class)
    public void checkAssetImportPreviewPeriod(AssetBusinessScope scope, int year, int month) {
        ensureAccountingMutationAllowed(scope, year, month, "导入固定资产");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void ensureAccountingMutationAllowed(FundBusinessScope scope, int year, int month, String actionName) {
        if (businessMapper == null) {
            throw new TenantLifecycleFenceException("企业期间固定读取依赖未就绪");
        }
        AccountingPeriodRow period = businessMapper.findFundBusinessMutationPeriod(scope, year, month);
        if (period == null) {
            throw new BusinessException(2302, "会计期间不存在", HttpStatus.NOT_FOUND);
        }
        if (period.getStatus() == null) {
            throw new TenantLifecycleFenceException("企业会计期间与年度启用关系不一致");
        }
        ensureAccountingMutationStatusAllowed(period.getStatus(), actionName);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void ensureAccountingMutationAllowed(VoucherBusinessScope scope, int year, int month, String actionName) {
        ensureVoucherMutationPeriod(scope, year, month, actionName, false);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void ensureOpenVoucherPeriod(VoucherBusinessScope scope, int year, int month, String actionName) {
        ensureVoucherMutationPeriod(scope, year, month, actionName, true);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean canDeleteVoucherInPeriod(VoucherBusinessScope scope, long voucherId, int year, int month) {
        scope.requirePermanentDeleteTarget(voucherId);
        // 预检把预期的期间阻断作为结果返回，避免跨事务代理将本次只读预检标为回滚。
        try {
            ensureVoucherMutationPeriod(scope, year, month, "永久删除凭证", false);
            return true;
        } catch (BusinessException unavailable) {
            if (Set.of(2302, 2312, 2326, 2334).contains(unavailable.code())) return false;
            throw unavailable;
        }
    }

    private void ensureVoucherMutationPeriod(VoucherBusinessScope scope, int year, int month, String actionName,
        boolean openOnly) {
        if (businessMapper == null) {
            throw new TenantLifecycleFenceException("企业期间固定读取依赖未就绪");
        }
        AccountingPeriodRow period = businessMapper.findVoucherBusinessMutationPeriod(scope, year, month);
        if (period == null) {
            throw new BusinessException(2302, "会计期间不存在", HttpStatus.NOT_FOUND);
        }
        if (period.getStatus() == null) {
            throw new TenantLifecycleFenceException("企业会计期间与年度启用关系不一致");
        }
        ensureAccountingMutationStatusAllowed(period.getStatus(), actionName);
        if (openOnly && !"进行中".equals(period.getStatus())) {
            throw new BusinessException(4001, "只有进行中的会计期间允许" + actionName, HttpStatus.BAD_REQUEST);
        }
    }

    /** 仅已锁定跨企待复核凭证可借用该凭证所属期间；年月不接收请求值。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void ensureAccountingMutationAllowed(TenantTableRouteService.CrossTenantVoucherWriteScope scope) {
        if(scope==null || businessMapper==null)throw new TenantLifecycleFenceException("跨企复核期间来源不可核");
        scope.requireCurrent();AccountingPeriodRow period=businessMapper.findCrossVoucherReviewPeriod(scope);
        if(period==null)throw new BusinessException(2302,"会计期间不存在",HttpStatus.NOT_FOUND);
        if(period.getStatus()==null)throw new TenantLifecycleFenceException("企业会计期间与年度启用关系不一致");
        ensureAccountingMutationStatusAllowed(period.getStatus(),scope.isReturnAction()?"退回凭证":"复核凭证");scope.requireCurrent();
    }
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void ensureAccountingMutationAllowed(ExternalVoucherWriteScope parent, int year, int month,
        String actionName) {
        AccountingPeriodRow period = requireExternalVoucherPeriod(parent, year, month);
        if (period.getStatus() == null) {
            throw new TenantLifecycleFenceException("企业会计期间与年度启用关系不一致");
        }
        ensureAccountingMutationStatusAllowed(period.getStatus(), actionName);
    }

    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public String requireExternalVoucherPeriodId(ExternalVoucherWriteScope parent, int year, int month) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),
                TransactionDefinition.ISOLATION_READ_COMMITTED)) {
            throw new TenantLifecycleFenceException("外部凭证期间身份须在原写入事务中读取");
        }
        AccountingPeriodRow period = requireExternalVoucherPeriod(parent, year, month);
        if (!Objects.equals(period.getYear(), year) || !Objects.equals(period.getMonth(), month)
            || period.getId() == null || period.getId().isEmpty()) {
            throw new TenantLifecycleFenceException("外部凭证期间身份不一致");
        }
        return period.getId();
    }

    private AccountingPeriodRow requireExternalVoucherPeriod(ExternalVoucherWriteScope parent, int year, int month) {
        if (businessMapper == null || tableRoutes == null) {
            throw new TenantLifecycleFenceException("外部凭证期间固定读取依赖未就绪");
        }
        AccountingPeriodRow period;
        try (ExternalVoucherPeriodReadScope scope = tableRoutes.currentExternalVoucherPeriodRead(parent, year)) {
            period = businessMapper.findExternalVoucherMutationPeriod(scope, year, month);
        }
        if (period == null) {
            throw new BusinessException(2302, "会计期间不存在", HttpStatus.NOT_FOUND);
        }
        return period;
    }

    private static void ensureAccountingMutationStatusAllowed(String status, String actionName) {
        if ("停用".equals(status)) {
            throw new BusinessException(2326, "启用期间之前的会计期间不可操作；如需启用，请先调整总账启用期间", HttpStatus.BAD_REQUEST);
        }
        if ("已关账".equals(status)) {
            throw new BusinessException(2334, "已关账期间禁止" + actionName, HttpStatus.BAD_REQUEST);
        }
        if ("已结账".equals(status)) {
            throw new BusinessException(2312, "已结账期间禁止" + actionName, HttpStatus.BAD_REQUEST);
        }
    }

    private void ensureCurrentYearPeriods(String tenantCode, int year) {
        YearMonth current = YearMonth.now(BUSINESS_ZONE);
        if (year != current.getYear()) {
            return;
        }
        for (int month = 1; month <= current.getMonthValue(); month++) {
            String id = id(tenantCode, year, month);
            if (repository.find(id).isEmpty()) {
                requireWritablePeriodYear(year);
                YearMonth ym = YearMonth.of(year, month);
                repository.save(new AccountingPeriodRecord(
                    id,
                    tenantCode,
                    year,
                    month,
                    year + "年" + month + "月",
                    ym.atDay(1),
                    ym.atEndOfMonth(),
                    "进行中",
                    0,
                    applicableRules(tenantCode, month).size(),
                    0
                ));
            }
        }
    }

    private void ensureCurrentYearPeriods(PeriodSession session, int year, Runnable beforeInsert) {
        YearMonth current = YearMonth.now(BUSINESS_ZONE);
        if (year != current.getYear()) return;
        for (int month = 1; month <= current.getMonthValue(); month++) {
            if (session.scope != null && !businessMapper.hasRegisteredEnabledPeriodOnOrBefore(session.scope, year, month)) continue;
            YearMonth naturalMonth = YearMonth.of(year, month);
            if (findNaturalMonth(session, naturalMonth).isPresent()) continue;
            beforeInsert.run();
            session.insertAndReadPeriod(new AccountingPeriodRecord(id(session.tenantCode(), year, month),
                session.tenantCode(), year, month, year + "年" + month + "月", naturalMonth.atDay(1),
                naturalMonth.atEndOfMonth(), "进行中", 0, applicableRules(session, month).size(), 0));
        }
    }

    private void guard(String tenantCode) {
        guard(tenantCode, false);
    }

    private void guard(String tenantCode, boolean exclusive) {
        if (lifecycleWriteGuard != null) {
            if (exclusive) lifecycleWriteGuard.lockForExclusiveEnabledTenant(tenantCode);
            else lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }

    private void ensureYearPeriods(String tenantCode, int year) {
        ensureCurrentYearPeriods(tenantCode, year);
        if (!repository.findByTenantAndYear(tenantCode, year).isEmpty()) {
            return;
        }
        requireWritablePeriodYear(year);
        YearMonth january = YearMonth.of(year, 1);
        repository.save(new AccountingPeriodRecord(
            id(tenantCode, year, 1),
            tenantCode,
            year,
            1,
            year + "年1月",
            january.atDay(1),
            january.atEndOfMonth(),
            "进行中",
            0,
            applicableRules(tenantCode, 1).size(),
            0
        ));
    }

    private void ensureYearPeriods(PeriodSession session, int year, Runnable beforeInsert) {
        ensureCurrentYearPeriods(session, year, beforeInsert);
        if (!session.findByTenantAndYear(year).isEmpty()) return;
        YearMonth january = YearMonth.of(year, 1);
        beforeInsert.run();
        session.insertAndReadPeriod(new AccountingPeriodRecord(id(session.tenantCode(), year, 1), session.tenantCode(), year, 1,
            year + "年1月", january.atDay(1), january.atEndOfMonth(), "进行中", 0,
            applicableRules(session, 1).size(), 0));
    }

    private AccountingPeriodRecord enabledPeriodRecord(PeriodSession session, int year) {
        return registeredEnabledPeriod(session, year)
            .orElseThrow(() -> new BusinessException(2302, "所选年度尚无已登记的启用期间", HttpStatus.NOT_FOUND));
    }

    private Optional<AccountingPeriodRecord> registeredEnabledPeriod(PeriodSession session, int year) {
        return session.findEnabledPeriodId(year).flatMap(session::find)
            .filter(period -> period.year() == year && session.tenantCode().equals(period.tenantCode())
                && period.month() >= 1 && period.month() <= 12
                && period.status() != null && ENABLED_REPORT_PERIOD_STATUSES.contains(period.status())
                && YearMonth.of(year, period.month()).atDay(1).equals(period.startDate())
                && YearMonth.of(year, period.month()).atEndOfMonth().equals(period.endDate()));
    }

    private List<CarryForwardRuleRecord> applicableRules(String tenantCode, int month) {
        return repository.findRules(tenantCode).stream()
            .filter(CarryForwardRuleRecord::enabled)
            .filter(rule -> appliesInMonth(rule.frequency(), month))
            .toList();
    }

    private List<CarryForwardRuleRecord> applicableRules(PeriodSession session, int month) {
        return session.findRules().stream()
            .filter(CarryForwardRuleRecord::enabled)
            .filter(rule -> appliesInMonth(rule.frequency(), month))
            .toList();
    }

    private List<CarryForwardRuleRecord> defaultRules(String tenantCode, CarryForwardMethod carryForwardMethod) {
        boolean monthlyEnabled = carryForwardMethod == CarryForwardMethod.income_statement;
        return List.of(
            new CarryForwardRuleRecord(
                "income", tenantCode, "收入结转", "损益类收入", "4103", "借转贷", "每月", monthlyEnabled, true
            ),
            new CarryForwardRuleRecord(
                "expense", tenantCode, "费用结转", "损益类费用", "4103", "贷转借", "每月", monthlyEnabled, true
            ),
            new CarryForwardRuleRecord(
                "profit", tenantCode, "利润分配", "本年利润", "4104", "借转贷", "仅12月", true, true
            )
        );
    }

    private int applicableProvisioningRules(List<CarryForwardRuleRow> rules, int month) {
        return (int) rules.stream()
            .filter(rule -> Boolean.TRUE.equals(rule.getEnabled()))
            .filter(rule -> appliesInMonth(rule.getFrequency(), month))
            .count();
    }

    private static boolean appliesInMonth(String frequency, int month) {
        return "每月".equals(frequency) || ("仅12月".equals(frequency) && month == 12);
    }

    private static void requireProvisioningContext(TenantService.ProvisioningContext context) {
        if (context == null || !TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new TenantLifecycleFenceException("会计期间初始化必须由企业创建事务发起");
        }
        context.requireTenantCode(context.tenantCode());
    }

    private List<CarryForwardEntryResponse> carryForwardEntries(List<CarryForwardRuleRecord> rules) {
        return rules.stream()
            .map(rule -> new CarryForwardEntryResponse(
                rule.ruleCode(),
                rule.ruleName(),
                rule.targetSubjectCode(),
                rule.direction(),
                BigDecimal.ZERO.setScale(2)
            ))
            .toList();
    }

    private void ensureRules(String tenantCode) {
        ensureRules(tenantCode, CarryForwardMethod.balance_sheet);
    }

    private void ensureRules(String tenantCode, CarryForwardMethod carryForwardMethod) {
        if (!repository.findRules(tenantCode).isEmpty()) {
            return;
        }
        defaultRules(tenantCode, carryForwardMethod).forEach(repository::saveRule);
    }

    private void ensureRules(PeriodSession session) {
        if (!session.findRules().isEmpty()) return;
        if (session.scope != null) {
            throw new TenantLifecycleFenceException("企业期间结转规则缺失，必须通过正式初始化流程修复");
        }
        defaultRules(session.tenantCode(), CarryForwardMethod.balance_sheet).forEach(session::saveRule);
    }

    private String nextCustomRuleCode(String tenantCode) {
        int max = repository.findRules(tenantCode).stream()
            .map(CarryForwardRuleRecord::ruleCode)
            .filter(code -> code.startsWith("custom_"))
            .map(code -> code.substring("custom_".length()))
            .mapToInt(value -> {
                try {
                    return Integer.parseInt(value);
                } catch (NumberFormatException ignored) {
                    return 0;
                }
            })
            .max()
            .orElse(0);
        return "custom_" + (max + 1);
    }

    private String nextCustomRuleCode(PeriodSession session) {
        int max = session.findRules().stream()
            .map(CarryForwardRuleRecord::ruleCode)
            .filter(code -> code.startsWith("custom_"))
            .map(code -> code.substring("custom_".length()))
            .mapToInt(value -> {
                try {
                    return Integer.parseInt(value);
                } catch (NumberFormatException ignored) {
                    return 0;
                }
            })
            .max()
            .orElse(0);
        return "custom_" + (max + 1);
    }

    private void validateRuleFields(
        String ruleName,
        String sourceScope,
        String targetSubjectCode,
        String direction,
        String frequency
    ) {
        if (ruleName == null || ruleName.isBlank()) {
            throw new BusinessException(2321, "规则名称不能为空", HttpStatus.BAD_REQUEST);
        }
        if (sourceScope == null || sourceScope.isBlank()) {
            throw new BusinessException(2322, "来源科目范围不能为空", HttpStatus.BAD_REQUEST);
        }
        if (targetSubjectCode == null || !targetSubjectCode.trim().matches("\\d{4,}")) {
            throw new BusinessException(2323, "目标科目必须为末级科目编码", HttpStatus.BAD_REQUEST);
        }
        if (!List.of("借转贷", "贷转借").contains(direction == null ? "" : direction.trim())) {
            throw new BusinessException(2324, "结转方向只能为借转贷或贷转借", HttpStatus.BAD_REQUEST);
        }
        if (!List.of("每月", "仅12月", "每年").contains(frequency == null ? "" : frequency.trim())) {
            throw new BusinessException(2325, "执行频次只能为每月、仅12月或每年", HttpStatus.BAD_REQUEST);
        }
    }

    private AccountingPeriodRecord period(String id, String tenantCode) {
        AccountingPeriodRecord period = repository.find(id)
            .orElseThrow(() -> new BusinessException(2302, "会计期间不存在", HttpStatus.NOT_FOUND));
        if (tenantCode != null && !period.tenantCode().equals(tenantCode)) {
            throw new BusinessException(2303, "会计期间不属于当前企业", HttpStatus.FORBIDDEN);
        }
        return period;
    }

    private AccountingPeriodRecord period(PeriodSession session, String id, String tenantCode) {
        AccountingPeriodRecord period = session.find(id)
            .orElseThrow(() -> new BusinessException(2302, "会计期间不存在", HttpStatus.NOT_FOUND));
        if (tenantCode != null && !period.tenantCode().equals(tenantCode)) {
            throw new BusinessException(2303, "会计期间不属于当前企业", HttpStatus.FORBIDDEN);
        }
        return period;
    }

    private AccountingPeriodRecord latestClosed(String tenantCode) {
        return repository.findByTenant(tenantCode).stream()
            .filter(period -> "已结账".equals(period.status()))
            .reduce((first, second) -> second)
            .orElseThrow(() -> new BusinessException(2316, "不存在已结账期间", HttpStatus.BAD_REQUEST));
    }

    private AccountingPeriodRecord latestClosed(PeriodSession session) {
        return session.findByTenant().stream()
            .filter(period -> "已结账".equals(period.status()))
            .reduce((first, second) -> second)
            .orElseThrow(() -> new BusinessException(2316, "不存在已结账期间", HttpStatus.BAD_REQUEST));
    }

    private AccountingPeriodResponse toResponse(AccountingPeriodRecord period, List<PeriodImpactResponse> impacts) {
        YearMonth current = YearMonth.now(BUSINESS_ZONE);
        return new AccountingPeriodResponse(
            period.id(),
            period.tenantCode(),
            period.year(),
            period.month(),
            period.periodName(),
            period.startDate(),
            period.endDate(),
            period.status(),
            period.year() == current.getYear() && period.month() == current.getMonthValue(),
            period.carriedRuleCount(),
            applicableRules(period.tenantCode(), period.month()).size(),
            period.draftVoucherCount(),
            impacts
        );
    }

    private AccountingPeriodResponse toResponse(PeriodSession session, AccountingPeriodRecord period,
        List<PeriodImpactResponse> impacts) {
        return toResponse(session, period, impacts, YearMonth.now(BUSINESS_ZONE));
    }

    private AccountingPeriodResponse toResponse(PeriodSession session, AccountingPeriodRecord period,
        List<PeriodImpactResponse> impacts, YearMonth current) {
        return new AccountingPeriodResponse(period.id(), period.tenantCode(), period.year(), period.month(),
            period.periodName(), period.startDate(), period.endDate(), period.status(),
            period.year() == current.getYear() && period.month() == current.getMonthValue(),
            period.carriedRuleCount(), applicableRules(session, period.month()).size(), period.draftVoucherCount(), impacts);
    }

    private AccountingPeriodResponse toAssetBusinessResponse(String tenantCode, AccountingPeriodRow period) {
        YearMonth current = YearMonth.now(BUSINESS_ZONE);
        return new AccountingPeriodResponse(period.getId(), tenantCode, period.getYear(), period.getMonth(),
            period.getPeriodName(), period.getStartDate(), period.getEndDate(), period.getStatus(),
            period.getYear() == current.getYear() && period.getMonth() == current.getMonthValue(),
            period.getCarriedRuleCount(), period.getEnabledRuleCount(), period.getDraftVoucherCount(), List.of());
    }

    private CarryForwardRuleResponse toRuleResponse(CarryForwardRuleRecord rule) {
        return new CarryForwardRuleResponse(
            rule.ruleCode(),
            rule.tenantCode(),
            rule.ruleName(),
            rule.sourceScope(),
            rule.targetSubjectCode(),
            rule.direction(),
            rule.frequency(),
            rule.enabled(),
            rule.systemPreset()
        );
    }

    private EnabledAccountingPeriodResponse toEnabledResponse(
        AccountingPeriodRecord period,
        boolean adjustable,
        String restrictionReason
    ) {
        return new EnabledAccountingPeriodResponse(
            period.tenantCode(),
            period.year(),
            period.month(),
            period.id(),
            period.year() + "-" + String.format("%02d", period.month()),
            period.startDate(),
            period.endDate(),
            adjustable,
            restrictionReason
        );
    }

    private void ensureOpen(AccountingPeriodRecord period) {
        if ("已结账".equals(period.status())) {
            throw new BusinessException(2305, "已结账期间不能修改或删除", HttpStatus.BAD_REQUEST);
        }
        if ("已关账".equals(period.status())) {
            throw new BusinessException(2333, "已关账期间不能修改或删除", HttpStatus.BAD_REQUEST);
        }
        if ("停用".equals(period.status())) {
            throw new BusinessException(2326, "启用期间之前的会计期间不可操作；如需启用，请先调整总账启用期间", HttpStatus.BAD_REQUEST);
        }
    }

    private boolean withinRegisteredEnablement(PeriodSession session, AccountingPeriodRecord period) {
        return session.scope == null || registeredEnabledPeriod(session, period.year())
            .filter(first -> period.month() >= first.month()).isPresent();
    }

    private void ensureActivePeriod(PeriodSession session, AccountingPeriodRecord period) {
        if ("停用".equals(period.status())) {
            throw new BusinessException(2326, "启用期间之前的会计期间不可操作；如需启用，请先调整总账启用期间", HttpStatus.BAD_REQUEST);
        }
        if (!withinRegisteredEnablement(session, period)) {
            throw new BusinessException(2326, "所选月份尚不在已登记的启用期间内", HttpStatus.BAD_REQUEST);
        }
    }

    private void ensurePeriodNotAccountClosed(AccountingPeriodRecord period, String message) {
        if ("已关账".equals(period.status())) {
            throw new BusinessException(2334, message, HttpStatus.BAD_REQUEST);
        }
    }

    private void ensureNoDataBeforeEnabledMonth(String tenantCode, int year, int enabledMonth) {
        List<String> blocked = repository.findByTenantAndYear(tenantCode, year).stream()
            .filter(period -> period.month() < enabledMonth)
            .filter(this::hasPeriodData)
            .map(AccountingPeriodRecord::periodName)
            .toList();
        if (!blocked.isEmpty()) {
            throw new BusinessException(
                2327,
                "启用期间之前已有业务数据，不能调整为该启用期间；请先清理：" + String.join("、", blocked),
                HttpStatus.BAD_REQUEST
            );
        }
    }

    private void ensureNoDataBeforeEnabledMonth(PeriodSession session, int year, int enabledMonth) {
        List<String> blocked = session.findByTenantAndYear(year).stream()
            .filter(period -> period.month() < enabledMonth)
            .filter(this::hasPeriodData)
            .map(AccountingPeriodRecord::periodName)
            .toList();
        if (!blocked.isEmpty()) {
            throw new BusinessException(2327,
                "启用期间之前已有业务数据，不能调整为该启用期间；请先清理：" + String.join("、", blocked),
                HttpStatus.BAD_REQUEST);
        }
    }

    private boolean hasPeriodData(AccountingPeriodRecord period) {
        return "已结账".equals(period.status()) || "已关账".equals(period.status()) || "已结转".equals(period.status()) || period.carriedRuleCount() > 0 || period.draftVoucherCount() > 0;
    }

    private void alignPeriodsWithEnabled(String tenantCode, int year) {
        repository.findEnabledPeriodId(tenantCode, year)
            .flatMap(repository::find)
            .ifPresent(enabled -> repository.findByTenantAndYear(tenantCode, year).forEach(period -> {
                if (period.month() < enabled.month() && !"停用".equals(period.status())) {
                    repository.save(period.disabledBeforeEnabled());
                } else if (period.month() >= enabled.month() && "停用".equals(period.status())) {
                    repository.save(period.resetCarryForward());
                }
            }));
    }

    private void alignPeriodsWithEnabled(PeriodSession session, int year, Runnable beforeUpdate) {
        session.findEnabledPeriodId(year).flatMap(session::find).ifPresent(enabled ->
            session.findByTenantAndYear(year).forEach(period -> {
                if (period.month() < enabled.month() && !"停用".equals(period.status())) {
                    beforeUpdate.run();
                    session.updateAndReadPeriod(period.disabledBeforeEnabled());
                } else if (period.month() >= enabled.month() && "停用".equals(period.status())) {
                    beforeUpdate.run();
                    session.updateAndReadPeriod(period.resetCarryForward());
                }
            }));
    }

    private List<String> periodOrderBlocking(AccountingPeriodRecord period) {
        return repository.findByTenantAndYear(period.tenantCode(), period.year()).stream()
            .filter(item -> item.month() < period.month())
            .filter(item -> !"停用".equals(item.status()))
            .filter(item -> "已关账".equals(period.status())
                ? !"已结账".equals(item.status())
                : !"已关账".equals(item.status()) && !"已结账".equals(item.status()))
            .map(item -> "已关账".equals(period.status())
                ? "必须先结账上一期间：" + item.periodName()
                : "必须先关账上一期间：" + item.periodName())
            .findFirst()
            .map(List::of)
            .orElseGet(List::of);
    }

    private List<String> periodOrderBlocking(PeriodSession session, AccountingPeriodRecord period) {
        return session.findByTenantAndYear(period.year()).stream()
            .filter(item -> item.month() < period.month())
            .filter(item -> !"停用".equals(item.status()))
            .filter(item -> "已关账".equals(period.status())
                ? !"已结账".equals(item.status())
                : !"已关账".equals(item.status()) && !"已结账".equals(item.status()))
            .map(item -> "已关账".equals(period.status())
                ? "必须先结账上一期间：" + item.periodName()
                : "必须先关账上一期间：" + item.periodName())
            .findFirst()
            .map(List::of)
            .orElseGet(List::of);
    }

    private static void requireAccountingYear(int year) {
        if (year < 1 || year > 9999) {
            throw new BusinessException(2304, "会计年度必须为 1-9999", HttpStatus.BAD_REQUEST);
        }
    }

    private static boolean isWritablePeriodYear(int year) {
        return year >= 1000 && year <= 9999;
    }

    private static void requireWritablePeriodYear(int year) {
        if (!isWritablePeriodYear(year)) {
            throw new BusinessException(2306, "会计期间起止日期须在1000-01-01至9999-12-31之间", HttpStatus.BAD_REQUEST);
        }
    }

    private void validateDates(int year, int month, LocalDate startDate, LocalDate endDate) {
        if (startDate.getYear() != year || startDate.getMonthValue() != month || endDate.getYear() != year || endDate.getMonthValue() != month) {
            throw new BusinessException(2306, "起止日期必须在会计期间所属年月内", HttpStatus.BAD_REQUEST);
        }
        if (endDate.isBefore(startDate)) {
            throw new BusinessException(2307, "结束日期不能早于开始日期", HttpStatus.BAD_REQUEST);
        }
    }

    private AccountingPeriodRecord createNextYearJanuary(PeriodSession session, int year) {
        int nextYear = year + 1;
        requireWritablePeriodYear(nextYear);
        YearMonth ym = YearMonth.of(nextYear, 1);
        var existingJanuary = findNaturalMonth(session, ym);
        if (existingJanuary.isPresent()) return existingJanuary.get();
        String periodId = id(session.tenantCode(), nextYear, 1);
        return session.insertAndReadPeriod(new AccountingPeriodRecord(periodId, session.tenantCode(), nextYear, 1,
            nextYear + "年1月", ym.atDay(1), ym.atEndOfMonth(), "进行中", 0,
            applicableRules(session, 1).size(), 0));
    }

    private List<PeriodImpactResponse> reverseCloseImpacts() {
        return List.of(
            new PeriodImpactResponse("财务报表", "当前期间正式报表将标记为已作废", "P5 接入真实报表状态检查"),
            new PeriodImpactResponse("固定资产", "如该期间已计提折旧，后续需先回滚折旧", "P4 接入真实折旧检查"),
            new PeriodImpactResponse("资金管理", "已结账期间流水恢复可编辑", "P4 接入真实资金锁定检查"),
            new PeriodImpactResponse("凭证管理", "该期间凭证恢复正常可操作状态", "P3 接入完整凭证状态")
        );
    }

    private void auditStatusChange(
        String action,
        AccountingPeriodRecord before,
        AccountingPeriodRecord after,
        boolean success,
        String failureReason
    ) {
        auditService.record(
            before.tenantCode(),
            action,
            "会计期间",
            before.id(),
            "原状态=" + before.status(),
            "新状态=" + after.status() + "；结果=" + (success ? "成功" : "失败") + (failureReason == null || failureReason.isBlank() ? "" : "；原因=" + failureReason)
        );
    }

    private String id(String tenantCode, int year, int month) {
        return tenantCode + "-" + year + "-" + month;
    }
}
