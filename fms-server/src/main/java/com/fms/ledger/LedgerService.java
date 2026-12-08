package com.fms.ledger;

import com.fms.auxiliary.AuxiliaryService.BusinessDimension;
import com.fms.auxiliary.AuxiliaryService.BusinessValue;
import com.fms.auxiliary.AuxiliaryService.LedgerGroupSelection;
import com.fms.initialbalance.InitialBalanceListResponse;
import com.fms.initialbalance.InitialBalanceRowResponse;
import com.fms.initialbalance.InitialBalanceService;
import com.fms.initialbalance.InitialBalanceService.LedgerAuxiliaryMatch;
import com.fms.initialbalance.InitialBalanceService.LedgerOpening;
import com.fms.external.ExternalApiPrincipal;
import com.fms.subject.AccountingSubjectResponse;
import com.fms.subject.AccountingSubjectService;
import com.fms.subject.AccountingSubjectService.JournalAccountKind;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessAction;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.ExternalAccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.ReportReadScope;
import com.fms.tenant.TenantTableRouteService.ReportWriteScope;
import com.fms.voucher.VoucherEntryAuxiliaryResponse;
import com.fms.voucher.VoucherEntryResponse;
import com.fms.voucher.VoucherResponse;
import com.fms.voucher.VoucherService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import com.fms.common.exception.BusinessException;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
@Service
public class LedgerService {
    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2);
    private static final String POSTED_STATUS = "已记账";
    private static final Comparator<VoucherResponse> VOUCHER_ORDER = Comparator.comparing(VoucherResponse::voucherDate)
        .thenComparing(LedgerService::ledgerNumber).thenComparingLong(VoucherResponse::voucherId);

    private final InitialBalanceService initialBalanceService;
    private final VoucherService voucherService;
    private final AccountingSubjectService subjectService;
    private final TenantTableRouteService routes;
    private final com.fms.period.AccountingPeriodService periodService;
    private final com.fms.auxiliary.AuxiliaryService auxiliaryService;

    public LedgerService(
        InitialBalanceService initialBalanceService,
        VoucherService voucherService,
        AccountingSubjectService subjectService
    ) {
        this(initialBalanceService, voucherService, subjectService, null);
    }

    public LedgerService(
        InitialBalanceService initialBalanceService,
        VoucherService voucherService,
        AccountingSubjectService subjectService,
        TenantTableRouteService routes
    ) {
        this(initialBalanceService, voucherService, subjectService, routes, null);
    }

    public LedgerService(InitialBalanceService initialBalanceService, VoucherService voucherService,
        AccountingSubjectService subjectService, TenantTableRouteService routes,
        com.fms.period.AccountingPeriodService periodService) {
        this(initialBalanceService, voucherService, subjectService, routes, periodService, null);
    }

    @Autowired
    public LedgerService(InitialBalanceService initialBalanceService, VoucherService voucherService,
        AccountingSubjectService subjectService, TenantTableRouteService routes,
        com.fms.period.AccountingPeriodService periodService, com.fms.auxiliary.AuxiliaryService auxiliaryService) {
        this.initialBalanceService = initialBalanceService;
        this.voucherService = voucherService;
        this.subjectService = subjectService;
        this.routes = routes;
        this.periodService = periodService;
        this.auxiliaryService = auxiliaryService;
    }

    public TrialBalanceResponse trialBalance(String tenantCode, int year, int month) {
        return trialBalance(tenantCode, year, month, null, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    com.fasterxml.jackson.databind.node.ObjectNode voucherDetail(long voucherId,
        java.util.function.Consumer<VoucherService.LedgerSourceFacts> verifySource) {
        return voucherService.detailVisibleForLedger(voucherId, verifySource);
    }

    record QueryCapture(long tenantId, QuerySources sources, Object response, int startMonth, int endMonth,
        Map<Integer, com.fms.period.AccountingPeriodService.LedgerPeriod> periods, QueryRange range,
        DerivationFacts derivationFacts) { }

    record DerivationFacts(Map<String, AccountingSubjectResponse> subjects, LedgerOpening opening,
        List<VoucherResponse> vouchers, boolean selfOnly, AuxiliarySelection auxiliary) { }

    record QueryRange(int year, int startMonth, int endMonth, java.time.LocalDate startDate, java.time.LocalDate endDate,
        List<com.fms.period.AccountingPeriodService.LedgerPeriodIdentity> periods, boolean allCreated) {
        QueryRange { periods = List.copyOf(periods); }
    }

    record QuerySources(Map<String, AccountingSubjectResponse> subjects, LedgerOpening opening,
        VoucherService.LedgerSourceFacts voucherFacts, VoucherService.LedgerSourceEnumeration voucherEnumeration,
        QueryRange range, Map<String, JournalAccountKind> journalKinds, AuxiliarySelection auxiliary) { }

    record AuxiliarySelection(BusinessDimension dimension, BusinessValue value, LedgerGroupSelection group,
        boolean stableValueRequired) {
        boolean emptyGroup() { return group != null && group.valueGroups().isEmpty(); }
        Set<String> stableValueIds() {
            return group != null ? group.valueGroups().keySet() : value != null ? Set.of(value.valueId()) : Set.of();
        }
    }

    record FilterOptions(List<com.fms.period.AccountingPeriodService.LedgerPeriodIdentity> periods,
        List<AccountingSubjectResponse> subjects, List<com.fms.auxiliary.AuxiliaryService.BusinessDimension> dimensions,
        List<com.fms.auxiliary.AuxiliaryService.BusinessValue> values, Map<String, JournalAccountKind> journalKinds,
        List<com.fms.auxiliary.AuxiliaryService.LedgerGroupNode> groups) {
        FilterOptions(List<com.fms.period.AccountingPeriodService.LedgerPeriodIdentity> periods,
            List<AccountingSubjectResponse> subjects, List<com.fms.auxiliary.AuxiliaryService.BusinessDimension> dimensions,
            List<com.fms.auxiliary.AuxiliaryService.BusinessValue> values) {
            this(periods, subjects, dimensions, values, Map.of(), List.of());
        }
    }

    FilterOptions readFilterOptions(LedgerQuerySnapshotService.Kind kind, int year,
        LedgerQuerySnapshotService.FilterOption option, String dimensionCode, Runnable authorize) {
        if (routes == null || periodService == null) throw new TenantLifecycleFenceException("账簿筛选读取依赖未就绪");
        var route = routes.currentView();
        if (option == LedgerQuerySnapshotService.FilterOption.PERIODS) {
            try (var scope = routes.currentLedgerPeriodLookup(route, kind.action())) {
                authorize.run();
                var periods = periodService.ledgerPeriodIdentities(scope, null, year, null);
                scope.checkCurrentAction();
                authorize.run();
                return new FilterOptions(periods, List.of(), List.of(), List.of());
            }
        }
        var trustedYear = routes.resolveAccountingBusinessYear(route, kind.action(), year);
        try (var scope = routes.currentAccountingBusinessRead(route, kind.action(), trustedYear)) {
            authorize.run();
            FilterOptions result = switch (option) {
                case SUBJECTS -> {
                    if (kind != LedgerQuerySnapshotService.Kind.JOURNAL) {
                        yield new FilterOptions(List.of(), subjectService.findBusinessSubjects(scope), List.of(), List.of());
                    }
                    var source = subjectService.journalSubjects(scope);
                    var subjects = source.subjects().stream().filter(subject -> source.kinds().containsKey(subject.subjectCode())).toList();
                    yield new FilterOptions(List.of(), subjects, List.of(), List.of(), source.kinds(), List.of());
                }
                case DIMENSIONS -> new FilterOptions(List.of(), List.of(), requireAuxiliaryOptions().businessDimensionOptions(scope), List.of());
                case VALUES -> new FilterOptions(List.of(), List.of(), List.of(), requireAuxiliaryOptions().businessValueOptions(scope, dimensionCode));
                case GROUPS -> new FilterOptions(List.of(), List.of(), List.of(), List.of(), Map.of(),
                    requireAuxiliaryOptions().ledgerGroupOptions(scope, dimensionCode));
                default -> throw new IllegalArgumentException("账簿筛选选项类型无效");
            };
            scope.checkCurrentAction();
            authorize.run();
            return result;
        }
    }

    private com.fms.auxiliary.AuxiliaryService requireAuxiliaryOptions() {
        if (auxiliaryService == null) throw new TenantLifecycleFenceException("账簿辅助选项读取依赖未就绪");
        return auxiliaryService;
    }

    public QueryCapture captureQuery(LedgerQuerySnapshotService.Query query, Runnable authorize, boolean render,
        QueryRange boundRange, java.util.function.Supplier<Long> creatorScope) {
        if (routes == null || periodService == null) throw new TenantLifecycleFenceException("账簿期间读取依赖未就绪");
        var route = routes.currentView();
        if (!query.tenantCode().equals(route.getTenantCode())) throw new BusinessException(403101, "账簿企业范围不符", HttpStatus.FORBIDDEN);
        QueryRange range = resolveQueryRange(route, query, authorize, boundRange);
        int start = range.startMonth();
        int coveredEnd = range.endMonth();
        var year = routes.resolveAccountingBusinessYear(route, query.kind().action(), range.year());
        try (var scope = routes.currentAccountingBusinessRead(route, query.kind().action(), year)) {
            authorize.run();
            Long creatorUserId = creatorScope.get();
            boolean journal = query.kind() == LedgerQuerySnapshotService.Kind.JOURNAL;
            var journalSource = journal ? subjectService.journalSubjects(scope) : null;
            var journalKinds = journalSource == null ? Map.<String, JournalAccountKind>of() : journalSource.kinds();
            var subjects = journalSource == null ? subjectsByCode(query.tenantCode(), range.year(), null, scope)
                : subjectsByCode(journalSource.subjects());
            var auxiliary = ledgerAuxiliarySelection(scope, query);
            String subjectCode = query.subjectCode();
            if (query.subjectId() != null) {
                subjectCode = resolveLedgerSubjectCode(query.subjectId(), subjects, scope);
            }
            boolean requireCurrentVersion = query.subjectId() != null || journal
                || query.kind() == LedgerQuerySnapshotService.Kind.DETAIL && subjectCode == null;
            var opening = creatorUserId == null ? ledgerOpening(query.tenantCode(), range.year(), start,
                query.auxiliaryDimension(), query.dimensionValueCode(), null, scope, requireCurrentVersion,
                auxiliary != null && auxiliary.emptyGroup() ? LedgerAuxiliaryMatch.NO_VALUES
                    : auxiliary != null && auxiliary.stableValueRequired() ? LedgerAuxiliaryMatch.BY_STABLE_VALUE : LedgerAuxiliaryMatch.BY_CODE,
                auxiliary == null ? Set.of() : auxiliary.stableValueIds())
                : new LedgerOpening(null, List.of(), periodService.ledgerPeriods(scope));
            for (var selected : range.periods()) {
                if (selected.month() < start || selected.month() > coveredEnd) continue;
                var observed = opening.periods().get(selected.month());
                if (observed == null || !selected.id().equals(observed.id()) || !selected.startDate().equals(observed.startDate())
                    || !selected.endDate().equals(observed.endDate())) {
                    throw new BusinessException(409102, "账簿期间来源已变化，请重新查询", HttpStatus.CONFLICT);
                }
            }
            if (!range.allCreated()) requireLedgerPeriods(opening, start, coveredEnd, false);
            requireLedgerScope(scope, query.tenantCode(), range.year());
            var voucherSource = voucherService.readLedgerSource(scope, range.year(), coveredEnd, query.includeUnposted(),
                range.endDate(), creatorUserId);
            var vouchers = requireLedgerOpening(voucherSource.vouchers(), opening, coveredEnd);
            if (requireCurrentVersion && vouchers.stream().anyMatch(voucher ->
                !scope.getVersionCode().equals(voucher.versionCode()) && !voucher.entries().isEmpty())) {
                throw generalSourceMissing("账簿凭证跨版本科目承接尚无法核实");
            }
            Set<String> journalSubjects = journal ? journalSubjectSelection(query, subjectCode, subjects, journalKinds, vouchers) : Set.of();
            Object response = null;
            if (render) {
                response = switch (query.kind()) {
                    case BALANCE -> LedgerQueryResponse.from(calculateTrialBalance(query.tenantCode(), range.year(), query.month(),
                        query.auxiliaryDimension(), query.dimensionValueCode(), start, coveredEnd, subjects, opening.rows(), vouchers,
                        query.includeUnposted(), opening.month(), range, auxiliary));
                    case GENERAL -> LedgerQueryResponse.from(generalLedgerFromSource(query, subjectCode, subjects, opening, vouchers, range,
                        creatorUserId != null, auxiliary));
                    case DETAIL -> LedgerQueryResponse.from(detailLedgerFromSource(query.tenantCode(), range.year(), query.month(),
                        subjectCode, query.auxiliaryDimension(), query.dimensionValueCode(), start, coveredEnd, subjects, opening, vouchers, range, auxiliary));
                    case JOURNAL -> LedgerQueryResponse.from(new JournalLedgerResponse(query.tenantCode(), range.year(), query.month(),
                        projectedEntryRowsFromSource(0, start, entry -> journalSubjects.contains(entry.subjectCode())
                            ? projectAuxiliary(entry, query.auxiliaryDimension(), query.dimensionValueCode(), auxiliary) : null,
                            opening, vouchers, range)));
                };
            }
            resolveQueryRange(route, query, authorize, range);
            authorize.run();
            if (auxiliary != null && !auxiliary.equals(ledgerAuxiliarySelection(scope, query))) {
                throw new BusinessException(409102, "账簿辅助筛选来源已变化，请重新查询", HttpStatus.CONFLICT);
            }
            scope.checkCurrentAction();
            var derivation = render && (query.kind() == LedgerQuerySnapshotService.Kind.BALANCE
                || query.kind() == LedgerQuerySnapshotService.Kind.GENERAL)
                ? new DerivationFacts(subjects, opening, vouchers, creatorUserId != null, auxiliary) : null;
            return new QueryCapture(scope.getTenantId(), new QuerySources(subjects, opening, voucherSource.facts(),
                voucherSource.enumeration(), range, journalKinds, auxiliary), response,
                start, coveredEnd, opening.periods(), range, derivation);
        }
    }

    private AuxiliarySelection ledgerAuxiliarySelection(AccountingBusinessReadScope scope, LedgerQuerySnapshotService.Query query) {
        var filter = query.stableAuxiliary();
        if (filter == null || !filter.needsStableValue()) {
            return ledgerAuxiliarySelection(scope, query.auxiliaryDimension(), query.dimensionValueCode());
        }
        var auxiliary = requireAuxiliaryOptions();
        var dimension = auxiliary.findBusinessDimension(scope, filter.typeId()).orElseThrow(() ->
            generalSourceMissing("所选辅助维度的本企来源无法核实"));
        if (filter.groupId() != null) {
            return new AuxiliarySelection(dimension, null,
                auxiliary.groupSelectionForLedger(scope, dimension.dimCode(), filter.groupId()), true);
        }
        var value = auxiliary.findBusinessValueById(scope, dimension.dimCode(), filter.valueId()).orElseThrow(() ->
            generalSourceMissing("所选辅助值ID的本企维度归属无法核实"));
        return new AuxiliarySelection(dimension, value, null, true);
    }

    private AuxiliarySelection ledgerAuxiliarySelection(AccountingBusinessReadScope scope, String dimensionCode, String dimensionValueCode) {
        if (scope == null || !hasAuxiliaryFilter(dimensionCode, dimensionValueCode)) return null;
        var auxiliary = requireAuxiliaryOptions();
        var dimension = auxiliary.findBusinessDimension(scope, dimensionCode.trim()).orElseThrow(() ->
            generalSourceMissing("所选辅助维度的本企来源无法核实"));
        var value = dimensionValueCode == null || dimensionValueCode.isBlank() ? null
            : auxiliary.findBusinessValue(scope, dimension.dimCode(), dimensionValueCode.trim()).orElseThrow(() ->
                generalSourceMissing("所选辅助值的本企维度归属无法核实"));
        return new AuxiliarySelection(dimension, value, null, false);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    Object renderDerivedLedger(LedgerQuerySnapshotService.Query query, QueryRange range, DerivationFacts facts) {
        return switch (query.kind()) {
            case GENERAL -> LedgerQueryResponse.from(generalLedgerFromSource(query, query.subjectCode(),
                facts.subjects(), facts.opening(), facts.vouchers(), range, facts.selfOnly(), facts.auxiliary()));
            case DETAIL -> LedgerQueryResponse.from(detailLedgerFromSource(query.tenantCode(), range.year(), query.month(),
                query.subjectCode(), query.auxiliaryDimension(), query.dimensionValueCode(), range.startMonth(), range.endMonth(),
                facts.subjects(), facts.opening(), facts.vouchers(), range, facts.auxiliary()));
            default -> throw new IllegalArgumentException("账簿子视图类型无效");
        };
    }

    private Set<String> journalSubjectSelection(LedgerQuerySnapshotService.Query query, String subjectCode,
        Map<String, AccountingSubjectResponse> subjects, Map<String, JournalAccountKind> kinds, List<VoucherResponse> vouchers) {
        if (vouchers.stream().flatMap(voucher -> voucher.entries().stream()).anyMatch(entry -> !subjects.containsKey(entry.subjectCode()))) {
            throw generalSourceMissing("日记账原分录科目来源无法核实");
        }
        var selectedKind = subjectCode == null ? null : kinds.get(subjectCode);
        if (subjectCode != null && (selectedKind == null || query.accountKind() != null && query.accountKind() != selectedKind)) {
            throw rangeInvalid("所选科目不属于请求的现金或银行科目范围");
        }
        Set<String> members = subjectCode == null ? kinds.keySet() : ledgerSubjectMembers(subjects, subjectCode);
        return members.stream().filter(code -> kinds.containsKey(code)
            && (query.accountKind() == null || query.accountKind() == kinds.get(code)))
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private String resolveLedgerSubjectCode(String subjectId, Map<String, AccountingSubjectResponse> subjects,
        AccountingBusinessReadScope scope) {
        var selected = subjects.values().stream().filter(subject -> subjectId.equals(subject.subjectId())).toList();
        if (selected.size() != 1) throw generalSourceMissing("所选科目不属于当前年度的已核科目版本");
        var subject = selected.getFirst();
        for (String code : ledgerSubjectMembers(subjects, subject.subjectCode())) {
            var member = subjects.get(code);
            if (member == null || member.subjectId() == null || member.stableSubjectId() == null
                || member.contentRevision() == null || !scope.getVersionCode().equals(member.versionCode())
                || member.year() != scope.getYear() || !scope.getTenantCode().equals(member.tenantCode())) {
                throw generalSourceMissing("所选科目及下级的原身份来源无法核实");
            }
        }
        return subject.subjectCode();
    }

    private QueryRange resolveQueryRange(TenantTableRouteService.Route route, LedgerQuerySnapshotService.Query query,
        Runnable authorize, QueryRange bound) {
        try (var lookup = routes.currentLedgerPeriodLookup(route, query.kind().action())) {
            authorize.run();
            if (bound != null) {
                var observed = periodService.ledgerPeriodIdentities(lookup, bound.periods().stream().map(period -> period.id()).toList(), null, null);
                if (!observed.equals(bound.periods())) throw new BusinessException(409102, "账簿期间来源已变化，请重新查询", HttpStatus.CONFLICT);
                lookup.checkCurrentAction();
                return bound;
            }
            var requested = query.periods();
            Integer year = requested.businessYear() == null ? query.year() == 0 ? null : query.year() : Integer.valueOf(requested.businessYear());
            if (query.year() != 0 && year != query.year()) throw rangeInvalid("新旧账簿年度不一致");
            List<com.fms.period.AccountingPeriodService.LedgerPeriodIdentity> selected;
            boolean allCreated = false;
            boolean identifiers = requested.periodId() != null || requested.startPeriodId() != null;
            if (identifiers) {
                var ids = requested.startPeriodId() == null ? List.of(requested.periodId())
                    : requested.startPeriodId().equals(requested.endPeriodId()) ? List.of(requested.startPeriodId())
                    : List.of(requested.startPeriodId(), requested.endPeriodId());
                var ends = periodService.ledgerPeriodIdentities(lookup, ids, null, null);
                if (ends.size() != ids.size()) throw rangeInvalid("所选会计期间不存在");
                var first = ends.stream().filter(period -> period.id().equals(ids.get(0))).findFirst().orElseThrow();
                var last = ends.stream().filter(period -> period.id().equals(ids.get(ids.size() - 1))).findFirst().orElseThrow();
                if (first.year() != last.year() || first.month() > last.month() || year != null && year != first.year()) throw rangeInvalid("账簿期间必须同年且顺序正确");
                if (query.month() != 0 && (first.month() != last.month() || query.month() != first.month())
                    || query.startMonth() != null && query.startMonth() != first.month()
                    || query.endMonth() != null && query.endMonth() != last.month()) throw rangeInvalid("新旧账簿期间不一致");
                var actual = first.month() == last.month() ? ends : periodService.ledgerPeriodIdentities(lookup, null, first.year(), null);
                selected = checkedRange(actual, first.month(), last.month());
            } else if (query.kind() == LedgerQuerySnapshotService.Kind.BALANCE && query.year() == 0 && query.month() == 0
                && query.startMonth() == null && query.endMonth() == null) {
                selected = periodService.ledgerPeriodIdentities(lookup, null, null, java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")));
                if (selected.size() != 1 || year != null && year != selected.get(0).year()) throw rangeInvalid("当前实际会计期间不存在或年度不一致");
            } else {
                if (year == null || query.year() == 0 && query.kind() != LedgerQuerySnapshotService.Kind.GENERAL) throw rangeInvalid("请提供业务年度或实际会计期间");
                var actual = periodService.ledgerPeriodIdentities(lookup, null, year, null);
                if (actual.isEmpty()) throw rangeInvalid("所选年度没有实际会计期间");
                if (query.month() == 0 && query.startMonth() == null && query.endMonth() == null) {
                    selected = actual.stream().filter(period -> !"停用".equals(period.status())).toList();
                    allCreated = true;
                } else {
                    int start = generalLedgerRangeStart(query.month(), query.startMonth());
                    int end = generalLedgerRangeEnd(query.month(), query.endMonth());
                    selected = checkedRange(actual, start, end);
                }
            }
            if (selected.isEmpty() || selected.stream().anyMatch(period -> "停用".equals(period.status()))) throw rangeInvalid("所选会计期间不存在或已停用");
            var first = selected.get(0);
            var last = selected.get(selected.size() - 1);
            var startDate = requested.startDate() == null ? first.startDate() : requested.startDate();
            var endDate = requested.endDate() == null ? last.endDate() : requested.endDate();
            if (startDate.isBefore(first.startDate()) || startDate.isAfter(last.endDate()) || endDate.isBefore(first.startDate())
                || endDate.isAfter(last.endDate()) || startDate.isAfter(endDate)) throw rangeInvalid("日期范围须位于所选实际期间内");
            var effective = selected.stream().filter(period -> !period.endDate().isBefore(startDate) && !period.startDate().isAfter(endDate)).toList();
            if (effective.isEmpty()) throw rangeInvalid("所选日期没有实际会计期间");
            lookup.checkCurrentAction();
            return new QueryRange(first.year(), effective.get(0).month(), effective.get(effective.size() - 1).month(),
                startDate, endDate, selected, allCreated);
        }
    }

    private List<com.fms.period.AccountingPeriodService.LedgerPeriodIdentity> checkedRange(
        List<com.fms.period.AccountingPeriodService.LedgerPeriodIdentity> actual, int start, int end) {
        if (start < 1 || end > 12 || start > end) throw rangeInvalid("账簿期间范围无效");
        var result = actual.stream().filter(period -> period.month() >= start && period.month() <= end).toList();
        if (result.size() != end - start + 1 || result.stream().anyMatch(period -> "停用".equals(period.status()))) throw rangeInvalid("范围内会计期间缺失或已停用");
        return result;
    }

    private static BusinessException rangeInvalid(String message) { return new BusinessException(400101, message, HttpStatus.BAD_REQUEST); }

    public TrialBalanceResponse trialBalance(
        String tenantCode,
        int year,
        int month,
        String dimensionCode,
        String dimensionValueCode
    ) {
        return trialBalance(tenantCode, year, month, dimensionCode, dimensionValueCode, null, null);
    }

    public TrialBalanceResponse trialBalance(
        String tenantCode,
        int year,
        int month,
        String dimensionCode,
        String dimensionValueCode,
        Integer startMonth,
        Integer endMonth
    ) {
        return trialBalanceInternal(tenantCode, year, month, dimensionCode, dimensionValueCode,
            startMonth, endMonth, null, AccountingBusinessAction.LEDGER_BALANCE_VIEW);
    }

    public TrialBalanceResponse trialBalance(ReportReadScope scope, int year, int month) {
        if (scope == null) throw new TenantLifecycleFenceException("报表试算表读取作用域无效");
        return trialBalanceForReport(scope.getTenantCode(), year, month,
            subjectService.findReportBusinessSubjects(scope, year),
            initialBalanceService.listForReport(scope, year), voucherService.listForReport(scope, year));
    }

    public TrialBalanceResponse trialBalance(ReportWriteScope scope, int year, int month) {
        if (scope == null) throw new TenantLifecycleFenceException("报表事务内试算表读取作用域无效");
        return trialBalanceForReport(scope.getTenantCode(), year, month,
            subjectService.findReportBusinessSubjects(scope, year),
            initialBalanceService.listForReport(scope, year), voucherService.listForReport(scope, year));
    }

    /** Read-only trial balance path for an authenticated external API principal. */
    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public TrialBalanceResponse trialBalanceForExternal(
        String tenantCode,
        int year,
        int month,
        String dimensionCode,
        String dimensionValueCode,
        Integer startMonth,
        Integer endMonth
    ) {
        try (ExternalAccountingBusinessReadScope scope = externalReadScope(year, tenantCode)) {
            return trialBalanceInternal(tenantCode, year, month, dimensionCode, dimensionValueCode,
                startMonth, endMonth, scope, null);
        }
    }

    private TrialBalanceResponse trialBalanceInternal(
        String tenantCode,
        int year,
        int month,
        String dimensionCode,
        String dimensionValueCode,
        Integer startMonth,
        Integer endMonth,
        ExternalAccountingBusinessReadScope externalScope,
        AccountingBusinessAction voucherReadAction
    ) {
        int rangeStart = generalLedgerRangeStart(month, startMonth);
        int rangeEnd = generalLedgerRangeEnd(month, endMonth);
        if (rangeStart > rangeEnd) {
            throw new BusinessException(5603, "科目余额表起始期间不能晚于结束期间", HttpStatus.BAD_REQUEST);
        }
        return withLedgerReadScope(tenantCode, year, voucherReadAction, externalScope, scope -> {
            Map<String, AccountingSubjectResponse> subjects = subjectsByCode(tenantCode, year, externalScope, scope);
            var opening = scope == null && externalScope == null && hasAuxiliaryFilter(dimensionCode, dimensionValueCode)
                ? new LedgerOpening(List.of())
                : ledgerOpening(tenantCode, year, startMonth == null && endMonth == null && month <= 0 ? null : rangeStart,
                    dimensionCode, dimensionValueCode, externalScope, scope);
            int coveredEnd = requireLedgerPeriods(opening, rangeStart, rangeEnd, endMonth == null && month <= 0);
            List<VoucherResponse> vouchers = vouchersForLedger(tenantCode, year, coveredEnd, false, externalScope, scope);
            return calculateTrialBalance(tenantCode, year, month, dimensionCode, dimensionValueCode, rangeStart,
                coveredEnd, subjects, opening.rows(), requireLedgerOpening(vouchers, opening, coveredEnd), false, opening.month(),
                null, ledgerAuxiliarySelection(scope, dimensionCode, dimensionValueCode));
        });
    }

    private TrialBalanceResponse trialBalanceForReport(String tenantCode, int year, int month,
        List<AccountingSubjectResponse> subjectRows, InitialBalanceListResponse initialBalances,
        List<VoucherResponse> vouchers) {
        int rangeStart = generalLedgerRangeStart(month, null);
        int rangeEnd = generalLedgerRangeEnd(month, null);
        if (rangeStart > rangeEnd) {
            throw new BusinessException(5603, "科目余额表起始期间不能晚于结束期间", HttpStatus.BAD_REQUEST);
        }
        return calculateTrialBalance(tenantCode, year, month, null, null, rangeStart, rangeEnd,
            subjectsByCode(subjectRows), initialBalances == null ? null : initialBalances.rows(), vouchers, false, null);
    }

    private TrialBalanceResponse calculateTrialBalance(String tenantCode, int year, int month,
        String dimensionCode, String dimensionValueCode, int rangeStart, int rangeEnd,
        Map<String, AccountingSubjectResponse> subjects, List<InitialBalanceRowResponse> initialBalances,
        List<VoucherResponse> vouchers, boolean includeUnposted, Integer openingMonth) {
        return calculateTrialBalance(tenantCode, year, month, dimensionCode, dimensionValueCode, rangeStart, rangeEnd,
            subjects, initialBalances, vouchers, includeUnposted, openingMonth, null, null);
    }

    private TrialBalanceResponse calculateTrialBalance(String tenantCode, int year, int month,
        String dimensionCode, String dimensionValueCode, int rangeStart, int rangeEnd,
        Map<String, AccountingSubjectResponse> subjects, List<InitialBalanceRowResponse> initialBalances,
        List<VoucherResponse> vouchers, boolean includeUnposted, Integer openingMonth, QueryRange range, AuxiliarySelection auxiliary) {
        Map<String, BalanceAccumulator> rows = new LinkedHashMap<>();
        if (initialBalances != null) {
            for (InitialBalanceRowResponse initialBalance : initialBalances) {
                if (!initialBalance.leaf()) continue;
                BalanceAccumulator row = row(rows, initialBalance.subjectCode(), initialBalance.subjectName(),
                    initialBalance.category(), initialBalance.direction());
                row.openingDebit = money(initialBalance.debitAmount());
                row.openingCredit = money(initialBalance.creditAmount());
            }
        }
        for (VoucherResponse voucher : vouchers) {
            if (voucher.month() > rangeEnd || afterEnd(voucher, range)) continue;
            if (!includeUnposted && !isPosted(voucher)) {
                continue;
            }
            for (var raw : voucher.entries()) {
                var entry = projectAuxiliary(raw, dimensionCode, dimensionValueCode, auxiliary);
                if (entry == null) continue;
                AccountingSubjectResponse subject = subjects.get(entry.subjectCode());
                BalanceAccumulator row = row(
                    rows,
                    entry.subjectCode(),
                    entry.subjectName(),
                    subject == null ? "" : subject.category(),
                    subject == null ? "" : subject.direction()
                );
                BigDecimal debit = money(entry.debitAmount());
                BigDecimal credit = money(entry.creditAmount());
                if (voucher.month() < rangeStart || beforeStart(voucher, range)) {
                    row.openingDebit = row.openingDebit.add(debit);
                    row.openingCredit = row.openingCredit.add(credit);
                } else if (voucher.month() <= rangeEnd) {
                    row.hasActivity = true;
                    row.periodDebit = row.periodDebit.add(debit);
                    row.periodCredit = row.periodCredit.add(credit);
                }
                row.yearDebit = row.yearDebit.add(debit);
                row.yearCredit = row.yearCredit.add(credit);
            }
        }

        List<LedgerBalanceRowResponse> responseRows = rows.values().stream()
            .filter(BalanceAccumulator::hasAmount)
            .map(row -> row.toResponse(Integer.valueOf(1).equals(openingMonth)))
            .toList();

        BigDecimal openingDebitTotal = sum(responseRows, LedgerBalanceRowResponse::openingDebit);
        BigDecimal openingCreditTotal = sum(responseRows, LedgerBalanceRowResponse::openingCredit);
        BigDecimal periodDebitTotal = sum(responseRows, LedgerBalanceRowResponse::periodDebit);
        BigDecimal periodCreditTotal = sum(responseRows, LedgerBalanceRowResponse::periodCredit);
        BigDecimal closingDebitTotal = sum(responseRows, LedgerBalanceRowResponse::closingDebit);
        BigDecimal closingCreditTotal = sum(responseRows, LedgerBalanceRowResponse::closingCredit);

        return new TrialBalanceResponse(
            tenantCode,
            year,
            month,
            responseRows,
            new LedgerSummaryResponse(
                openingDebitTotal,
                openingCreditTotal,
                periodDebitTotal,
                periodCreditTotal,
                closingDebitTotal,
                closingCreditTotal,
                periodDebitTotal.compareTo(periodCreditTotal) == 0
            )
        );
    }

    public GeneralLedgerResponse generalLedger(String tenantCode, int year, int month, String subjectCode) {
        return generalLedger(tenantCode, year, month, subjectCode, false);
    }

    public GeneralLedgerResponse generalLedger(
        String tenantCode,
        int year,
        int month,
        String subjectCode,
        boolean includeUnposted
    ) {
        return generalLedger(tenantCode, year, month, subjectCode, includeUnposted, null, null);
    }

    public GeneralLedgerResponse generalLedger(
        String tenantCode,
        int year,
        int month,
        String subjectCode,
        boolean includeUnposted,
        String dimensionCode,
        String dimensionValueCode
    ) {
        return generalLedger(tenantCode, year, month, subjectCode, includeUnposted, dimensionCode, dimensionValueCode, null, null);
    }

    public GeneralLedgerResponse generalLedger(
        String tenantCode,
        int year,
        int month,
        String subjectCode,
        boolean includeUnposted,
        String dimensionCode,
        String dimensionValueCode,
        Integer startMonth,
        Integer endMonth
    ) {
        return generalLedger(tenantCode, year, month, subjectCode, includeUnposted, dimensionCode, dimensionValueCode, startMonth, endMonth, false);
    }

    public GeneralLedgerResponse generalLedger(
        String tenantCode,
        int year,
        int month,
        String subjectCode,
        boolean includeUnposted,
        String dimensionCode,
        String dimensionValueCode,
        Integer startMonth,
        Integer endMonth,
        boolean showChildLedgers
    ) {
        return generalLedgerInternal(
            tenantCode, year, month, subjectCode, includeUnposted, dimensionCode, dimensionValueCode,
            startMonth, endMonth, showChildLedgers, null, AccountingBusinessAction.LEDGER_GENERAL_VIEW
        );
    }

    /** Read-only general-ledger path for an authenticated external API principal. */
    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public GeneralLedgerResponse generalLedgerForExternal(
        String tenantCode,
        int year,
        int month,
        String subjectCode,
        boolean includeUnposted,
        String dimensionCode,
        String dimensionValueCode,
        Integer startMonth,
        Integer endMonth
    ) {
        try (ExternalAccountingBusinessReadScope scope = externalReadScope(year, tenantCode)) {
            return generalLedgerInternal(tenantCode, year, month, subjectCode, includeUnposted, dimensionCode,
                dimensionValueCode, startMonth, endMonth, false, scope, null);
        }
    }

    private GeneralLedgerResponse generalLedgerInternal(
        String tenantCode,
        int year,
        int month,
        String subjectCode,
        boolean includeUnposted,
        String dimensionCode,
        String dimensionValueCode,
        Integer startMonth,
        Integer endMonth,
        boolean showChildLedgers,
        ExternalAccountingBusinessReadScope externalScope,
        AccountingBusinessAction voucherReadAction
    ) {
        int rangeStart = generalLedgerRangeStart(month, startMonth);
        int rangeEnd = generalLedgerRangeEnd(month, endMonth);
        if (rangeStart > rangeEnd) {
            throw new BusinessException(5603, "总账起始期间不能晚于结束期间", HttpStatus.BAD_REQUEST);
        }
        return withLedgerReadScope(tenantCode, year, voucherReadAction, externalScope, scope -> {
            Map<String, AccountingSubjectResponse> subjects =
                subjectsByCode(tenantCode, year, externalScope, scope);
            Integer requestedStart = startMonth == null && endMonth == null && month <= 0 ? null : rangeStart;
            var opening = ledgerOpening(tenantCode, year, requestedStart,
                dimensionCode, dimensionValueCode, externalScope, scope);
            int coveredEnd = requireLedgerPeriods(opening, rangeStart, rangeEnd, endMonth == null && month <= 0);
            var vouchers = requireLedgerOpening(vouchersForLedger(tenantCode, year, coveredEnd, includeUnposted,
                externalScope, scope), opening, coveredEnd);
            return generalLedgerInScope(tenantCode, year, month, subjectCode, includeUnposted, dimensionCode,
                dimensionValueCode, rangeStart, coveredEnd, startMonth == null && endMonth == null,
                showChildLedgers, subjects, opening, vouchers, null,
                ledgerAuxiliarySelection(scope, dimensionCode, dimensionValueCode));
        });
    }

    private GeneralLedgerResponse generalLedgerInScope(String tenantCode, int year, int month, String subjectCode,
        boolean includeUnposted, String dimensionCode, String dimensionValueCode, int rangeStart, int rangeEnd,
        boolean singleMonthFallback, boolean showChildLedgers, Map<String, AccountingSubjectResponse> subjects,
        LedgerOpening opening, List<VoucherResponse> vouchers, QueryRange range, AuxiliarySelection auxiliary) {
        String basis = includeUnposted ? "非正式/试算口径" : "正式口径";
        AccountingSubjectResponse subject = subjects.get(subjectCode);
        var members = ledgerSubjectMembers(subjects, subjectCode);
        if (showChildLedgers && members.size() > 1) {
            List<GeneralLedgerRowResponse> childRows = new ArrayList<>();
            var displayed = new ArrayList<String>();
            displayed.add(subjectCode);
            members.stream().filter(code -> !subjectCode.equals(code)).sorted().forEach(displayed::add);
            for (String displayedCode : displayed) {
                childRows.addAll(generalLedgerInScope(
                    tenantCode, year, month, displayedCode, includeUnposted, dimensionCode, dimensionValueCode,
                    rangeStart, rangeEnd, singleMonthFallback, false, subjects, opening, vouchers, range, auxiliary
                ).rows());
            }
            return new GeneralLedgerResponse(tenantCode, year, month, subjectCode,
                subject == null ? "" : subject.subjectName(), basis, childRows);
        }
        Map<Integer, GeneralLedgerMovement> movements = new LinkedHashMap<>();
        for (VoucherResponse voucher : vouchers) {
            if (afterEnd(voucher, range)) continue;
            for (var raw : voucher.entries()) {
                if (!members.contains(raw.subjectCode())) continue;
                var entry = projectAuxiliary(raw, dimensionCode, dimensionValueCode, auxiliary);
                if (entry == null) continue;
                GeneralLedgerMovement movement = movements.computeIfAbsent(voucher.month(), ignored -> new GeneralLedgerMovement());
                movement.debit = movement.debit.add(money(entry.debitAmount()));
                movement.credit = movement.credit.add(money(entry.creditAmount()));
                if (beforeStart(voucher, range)) {
                    movement.beforeDebit = movement.beforeDebit.add(money(entry.debitAmount()));
                    movement.beforeCredit = movement.beforeCredit.add(money(entry.creditAmount()));
                }
            }
        }
        return renderGeneral(tenantCode, year, month, subjectCode, subject == null ? "" : subject.subjectName(), basis,
            rangeStart, rangeEnd, singleMonthFallback, opening, openingBalance(opening.rows(), members), movements);
    }

    private GeneralLedgerResponse renderGeneral(String tenantCode, int year, int month, String subjectCode, String subjectName,
        String basis, int rangeStart, int rangeEnd, boolean singleMonthFallback, LedgerOpening opening,
        BigDecimal initialBalance, Map<Integer, GeneralLedgerMovement> movements) {
        BigDecimal runningBalance = initialBalance;
        BigDecimal yearDebit = ZERO;
        BigDecimal yearCredit = ZERO;
        boolean hasYearToDateOpening = opening.month() == null || opening.month() == 1;
        List<GeneralLedgerRowResponse> rows = new ArrayList<>();
        for (int candidateMonth = opening.month() == null ? 1 : opening.month(); candidateMonth <= rangeEnd; candidateMonth++) {
            GeneralLedgerMovement movement = movements.get(candidateMonth);
            BigDecimal fullDebit = movement == null ? ZERO : movement.debit;
            BigDecimal fullCredit = movement == null ? ZERO : movement.credit;
            BigDecimal beforeDebit = movement == null ? ZERO : movement.beforeDebit;
            BigDecimal beforeCredit = movement == null ? ZERO : movement.beforeCredit;
            BigDecimal periodDebit = fullDebit.subtract(beforeDebit);
            BigDecimal periodCredit = fullCredit.subtract(beforeCredit);
            BigDecimal effectiveOpening = runningBalance.add(beforeDebit).subtract(beforeCredit);
            BigDecimal closingBalance = runningBalance.add(fullDebit).subtract(fullCredit);
            yearDebit = yearDebit.add(fullDebit);
            yearCredit = yearCredit.add(fullCredit);
            var period = opening.periods().get(candidateMonth);
            boolean shouldShow = candidateMonth >= rangeStart
                && (period != null || movement != null || singleMonthFallback && candidateMonth == month);
            if (shouldShow) {
                rows.add(new GeneralLedgerRowResponse(
                    subjectCode,
                    subjectName,
                    year,
                    candidateMonth,
                    balanceDirection(effectiveOpening),
                    effectiveOpening.abs(),
                    periodDebit,
                    periodCredit,
                    hasYearToDateOpening ? yearDebit : null,
                    hasYearToDateOpening ? yearCredit : null,
                    balanceDirection(closingBalance),
                    closingBalance.abs(),
                    period == null ? null : period.id()
                ));
            }
            runningBalance = closingBalance;
        }
        return new GeneralLedgerResponse(
            tenantCode,
            year,
            month,
            subjectCode,
            subjectName,
            basis,
            rows
        );
    }

    private GeneralLedgerResponse generalLedgerFromSource(LedgerQuerySnapshotService.Query query, String subjectCode,
        Map<String, AccountingSubjectResponse> subjects, LedgerOpening opening, List<VoucherResponse> vouchers,
        QueryRange range, boolean selfOnly, AuxiliarySelection auxiliary) {
        var filter = query.generalFilter();
        Map<String, String> names = new java.util.TreeMap<>();
        subjects.values().forEach(subject -> names.put(subject.subjectCode(), subject.subjectName()));
        Map<String, List<String>> ancestors = new java.util.HashMap<>();
        Map<String, BigDecimal> initial = new java.util.HashMap<>();
        Map<String, Map<Integer, GeneralLedgerMovement>> movements = new java.util.HashMap<>();
        for (var row : opening.rows()) {
            names.putIfAbsent(row.subjectCode(), row.subjectName() == null ? "" : row.subjectName());
            if (!row.leaf()) continue;
            BigDecimal amount = money(row.debitAmount()).subtract(money(row.creditAmount()));
            for (String code : generalAncestors(row.subjectCode(), subjects, ancestors)) initial.merge(code, amount, BigDecimal::add);
        }
        // 原分录只枚举一次，按真实父链归集；展示父子不重复扫描凭证或创建新事实。
        for (var voucher : vouchers) {
            if (afterEnd(voucher, range)) continue;
            for (var raw : voucher.entries()) {
                if (raw.subjectCode() == null || raw.subjectCode().isBlank()) throw generalSourceMissing("总账科目来源无法核实");
                names.putIfAbsent(raw.subjectCode(), raw.subjectName() == null ? "" : raw.subjectName());
                var entry = projectAuxiliary(raw, query.auxiliaryDimension(), query.dimensionValueCode(), auxiliary);
                if (entry == null) continue;
                boolean before = beforeStart(voucher, range);
                BigDecimal debit = money(entry.debitAmount()), credit = money(entry.creditAmount());
                for (String code : generalAncestors(entry.subjectCode(), subjects, ancestors)) {
                    var movement = movements.computeIfAbsent(code, ignored -> new java.util.HashMap<>())
                        .computeIfAbsent(voucher.month(), ignored -> new GeneralLedgerMovement());
                    movement.debit = movement.debit.add(debit); movement.credit = movement.credit.add(credit);
                    if (before) {
                        movement.beforeDebit = movement.beforeDebit.add(debit); movement.beforeCredit = movement.beforeCredit.add(credit);
                    } else movement.hasActivity = true;
                }
            }
        }
        var matched = new java.util.HashSet<String>();
        for (var entry : names.entrySet()) {
            if (subjectCode != null ? subjectCode.equals(entry.getKey()) : filter.subjectKeyword() == null
                || entry.getKey().toLowerCase(java.util.Locale.ROOT).contains(filter.subjectKeyword())
                || entry.getValue().toLowerCase(java.util.Locale.ROOT).contains(filter.subjectKeyword())) matched.add(entry.getKey());
        }
        if (subjectCode != null && matched.isEmpty()) throw generalSourceMissing("所选总账科目来源无法核实");
        List<GeneralLedgerRowResponse> rows = new ArrayList<>();
        String basis = query.includeUnposted() ? "非正式/试算口径" : "正式口径";
        for (var entry : names.entrySet()) {
            String code = entry.getKey();
            if (selfOnly && !movements.containsKey(code)) continue;
            List<String> lineage = generalAncestors(code, subjects, ancestors);
            if (!matched.contains(code) && (!query.showChildLedgers() || lineage.stream().noneMatch(matched::contains))) continue;
            var subject = subjects.get(code);
            if (subject != null && !subject.enabled() && !filter.showDisabled()) continue;
            if (filter.levelFrom() != null || filter.levelTo() != null || !"ALL".equals(filter.subjectLevel())) {
                if (subject == null || subject.level() < 1) throw generalSourceMissing("总账科目级次来源无法核实");
                if (filter.levelFrom() != null && subject.level() < filter.levelFrom()
                    || filter.levelTo() != null && subject.level() > filter.levelTo()
                    || "FIRST".equals(filter.subjectLevel()) && subject.level() != 1
                    || "LEAF".equals(filter.subjectLevel()) && !subject.leaf()) continue;
            }
            String name = entry.getValue();
            if (filter.showFullName()) {
                var path = new ArrayList<String>();
                for (int index = lineage.size() - 1; index >= 0; index--) path.add(names.getOrDefault(lineage.get(index), ""));
                name = String.join(" / ", path);
            }
            var monthly = movements.getOrDefault(code, Map.of());
            var rendered = renderGeneral(query.tenantCode(), range.year(), query.month(), code, name, basis,
                range.startMonth(), range.endMonth(), false, opening, initial.getOrDefault(code, ZERO), monthly).rows();
            if (filter.hideZero() && rendered.stream().allMatch(row -> row.openingBalance().signum() == 0 && row.closingBalance().signum() == 0)
                && monthly.values().stream().noneMatch(movement -> movement.hasActivity)) continue;
            rows.addAll(rendered);
        }
        return new GeneralLedgerResponse(query.tenantCode(), range.year(), query.month(), subjectCode,
            subjectCode == null ? "" : names.getOrDefault(subjectCode, ""), basis, List.copyOf(rows));
    }

    private List<String> generalAncestors(String original, Map<String, AccountingSubjectResponse> subjects,
        Map<String, List<String>> cache) {
        if (original == null || original.isBlank()) throw generalSourceMissing("总账科目来源无法核实");
        var cached = cache.get(original);
        if (cached != null) return cached;
        var path = new ArrayList<String>();
        var seen = new java.util.HashSet<String>();
        String code = original;
        while (code != null && !code.isBlank()) {
            if (!seen.add(code)) throw generalSourceMissing("总账科目层级存在循环");
            path.add(code);
            var subject = subjects.get(code);
            String parent = subject == null ? null : subject.parentCode();
            if (parent != null && !parent.isBlank() && !subjects.containsKey(parent)) throw generalSourceMissing("总账父级科目来源无法核实");
            code = parent;
        }
        var result = List.copyOf(path); cache.put(original, result); return result;
    }

    private static BusinessException generalSourceMissing(String message) {
        return new BusinessException(409104, message, HttpStatus.CONFLICT);
    }

    private java.util.Set<String> ledgerSubjectMembers(Map<String, AccountingSubjectResponse> subjects, String ancestorCode) {
        var members = new java.util.LinkedHashSet<String>();
        members.add(ancestorCode);
        if (!subjects.containsKey(ancestorCode)) return java.util.Set.copyOf(members);
        for (var subject : subjects.values()) {
            if (isGeneralLedgerDescendant(subjects, subject, ancestorCode)) members.add(subject.subjectCode());
        }
        return java.util.Set.copyOf(members);
    }

    private boolean isGeneralLedgerDescendant(
        Map<String, AccountingSubjectResponse> subjects,
        AccountingSubjectResponse subject,
        String ancestorCode
    ) {
        String parentCode = subject.parentCode();
        var visited = new java.util.HashSet<String>();
        visited.add(subject.subjectCode());
        while (parentCode != null && !parentCode.isBlank()) {
            if (!visited.add(parentCode)) {
                throw new BusinessException(409104, "账簿科目层级来源无法核实", HttpStatus.CONFLICT);
            }
            if (ancestorCode.equals(parentCode)) {
                return true;
            }
            AccountingSubjectResponse parent = subjects.get(parentCode);
            parentCode = parent == null ? "" : parent.parentCode();
        }
        return false;
    }

    public DetailLedgerResponse detailLedger(String tenantCode, int year, int month, String subjectCode) {
        return detailLedger(tenantCode, year, month, subjectCode, null, null);
    }

    public DetailLedgerResponse detailLedger(
        String tenantCode,
        int year,
        int month,
        String subjectCode,
        String dimensionCode,
        String dimensionValueCode
    ) {
        return detailLedger(tenantCode, year, month, subjectCode, dimensionCode, dimensionValueCode, null, null);
    }

    public DetailLedgerResponse detailLedger(
        String tenantCode,
        int year,
        int month,
        String subjectCode,
        String dimensionCode,
        String dimensionValueCode,
        Integer startMonth,
        Integer endMonth
    ) {
        return detailLedger(tenantCode, year, month, subjectCode, dimensionCode, dimensionValueCode,
            startMonth, endMonth, AccountingBusinessAction.LEDGER_DETAIL_VIEW);
    }

    private DetailLedgerResponse detailLedger(
        String tenantCode,
        int year,
        int month,
        String subjectCode,
        String dimensionCode,
        String dimensionValueCode,
        Integer startMonth,
        Integer endMonth,
        AccountingBusinessAction voucherReadAction
    ) {
        return withLedgerReadScope(tenantCode, year, voucherReadAction, null, scope -> detailLedgerInScope(
            tenantCode, year, month, subjectCode, dimensionCode, dimensionValueCode, startMonth, endMonth,
            scope));
    }

    private DetailLedgerResponse detailLedgerInScope(
        String tenantCode,
        int year,
        int month,
        String subjectCode,
        String dimensionCode,
        String dimensionValueCode,
        Integer startMonth,
        Integer endMonth,
        AccountingBusinessReadScope businessScope
    ) {
        int rangeStart = generalLedgerRangeStart(month, startMonth);
        int rangeEnd = generalLedgerRangeEnd(month, endMonth);
        if (rangeStart > rangeEnd) {
            throw new BusinessException(5603, "明细账起始期间不能晚于结束期间", HttpStatus.BAD_REQUEST);
        }
        Map<String, AccountingSubjectResponse> subjects = subjectsByCode(tenantCode, year, null, businessScope);
        var opening = businessScope == null && hasAuxiliaryFilter(dimensionCode, dimensionValueCode) ? new LedgerOpening(List.of())
            : ledgerOpening(tenantCode, year, startMonth == null && endMonth == null && month <= 0 ? null : rangeStart,
                dimensionCode, dimensionValueCode, null, businessScope);
        int coveredEnd = requireLedgerPeriods(opening, rangeStart, rangeEnd, endMonth == null && month <= 0);
        var vouchers = requireLedgerOpening(vouchersForLedger(tenantCode, year, coveredEnd, false, null, businessScope), opening, coveredEnd);
        return detailLedgerFromSource(tenantCode, year, month, subjectCode, dimensionCode, dimensionValueCode,
            rangeStart, coveredEnd, subjects, opening, vouchers, null,
            ledgerAuxiliarySelection(businessScope, dimensionCode, dimensionValueCode));
    }

    private DetailLedgerResponse detailLedgerFromSource(String tenantCode, int year, int month, String subjectCode,
        String dimensionCode, String dimensionValueCode, int rangeStart, int rangeEnd, Map<String, AccountingSubjectResponse> subjects,
        LedgerOpening opening, List<VoucherResponse> vouchers, QueryRange range, AuxiliarySelection auxiliary) {
        if (subjectCode == null) {
            // 期初的非末级余额是下级汇总，逐科目明细只能用直接期初事实。
            var directOpening = new LedgerOpening(opening.month(), opening.rows().stream()
                .filter(InitialBalanceRowResponse::leaf).toList(), opening.periods());
            var rows = projectedEntryRowsFromSource(0, rangeStart, entry -> {
                String code = entry.subjectCode();
                if (code == null || !subjects.containsKey(code)) throw generalSourceMissing("明细账分录科目来源无法核实");
                return projectAuxiliary(entry, dimensionCode, dimensionValueCode, auxiliary);
            }, directOpening, vouchers, range);
            return new DetailLedgerResponse(tenantCode, year, month <= 0 ? rangeEnd : month, null, "", rows);
        }
        var subject = subjects.get(subjectCode);
        var members = ledgerSubjectMembers(subjects, subjectCode);
        BigDecimal runningBalance = openingBalance(opening.rows(), members);
        List<LedgerEntryRowResponse> rows = new ArrayList<>();
        for (VoucherResponse voucher : vouchers.stream().sorted(VOUCHER_ORDER).toList()) {
            if (afterEnd(voucher, range)) continue;
            int sequence = 0;
            for (var raw : voucher.entries()) {
                // 按07实际数组位置保持分录顺序，筛选后也保留原序号。
                sequence++;
                if (!members.contains(raw.subjectCode())) continue;
                var entry = projectAuxiliary(raw, dimensionCode, dimensionValueCode, auxiliary);
                if (entry == null) continue;
                runningBalance = runningBalance.add(money(entry.debitAmount())).subtract(money(entry.creditAmount()));
                if (voucher.month() >= rangeStart && !beforeStart(voucher, range)) {
                    rows.add(ledgerEntryRow(voucher, entry, sequence, runningBalance, opening));
                }
            }
        }
        return new DetailLedgerResponse(
            tenantCode,
            year,
            month <= 0 ? rangeEnd : month,
            subjectCode,
            subject == null ? "" : subject.subjectName(),
            rows
        );
    }

    public JournalLedgerResponse cashBankJournal(String tenantCode, int year, int month) {
        return cashBankJournal(tenantCode, year, month, null, null);
    }

    public JournalLedgerResponse cashBankJournal(
        String tenantCode,
        int year,
        int month,
        String dimensionCode,
        String dimensionValueCode
    ) {
        return cashBankJournal(tenantCode, year, month, dimensionCode, dimensionValueCode,
            AccountingBusinessAction.LEDGER_JOURNAL_VIEW);
    }

    private JournalLedgerResponse cashBankJournal(
        String tenantCode,
        int year,
        int month,
        String dimensionCode,
        String dimensionValueCode,
        AccountingBusinessAction voucherReadAction
    ) {
        List<LedgerEntryRowResponse> rows = entryRows(
            tenantCode,
            year,
            month,
            entry -> isCashOrBank(entry.subjectCode()),
            dimensionCode, dimensionValueCode,
            voucherReadAction
        );
        return new JournalLedgerResponse(tenantCode, year, month, rows);
    }

    public LedgerFileResponse export(
        String tenantCode,
        int year,
        int month,
        String ledgerType,
        String subjectCode,
        String dimensionCode,
        String dimensionValueCode,
        String format,
        boolean includeUnposted
    ) {
        return export(tenantCode, year, month, ledgerType, subjectCode, dimensionCode, dimensionValueCode, format, includeUnposted, null, null);
    }

    public LedgerFileResponse export(
        String tenantCode,
        int year,
        int month,
        String ledgerType,
        String subjectCode,
        String dimensionCode,
        String dimensionValueCode,
        String format,
        boolean includeUnposted,
        Integer startMonth,
        Integer endMonth
    ) {
        return export(tenantCode, year, month, ledgerType, subjectCode, dimensionCode, dimensionValueCode, format, includeUnposted, startMonth, endMonth, false);
    }

    public LedgerFileResponse export(
        String tenantCode,
        int year,
        int month,
        String ledgerType,
        String subjectCode,
        String dimensionCode,
        String dimensionValueCode,
        String format,
        boolean includeUnposted,
        Integer startMonth,
        Integer endMonth,
        boolean showChildLedgers
    ) {
        List<List<String>> rows = exportRows(
            tenantCode, year, month, ledgerType, subjectCode, dimensionCode, dimensionValueCode, includeUnposted, startMonth, endMonth, showChildLedgers
        );
        String suffix = isExcel(format) ? "xlsx" : "csv";
        String subjectPart = subjectCode == null || subjectCode.isBlank() ? "" : "-" + subjectCode;
        String fileName = "ledger-" + normalizeLedgerType(ledgerType) + "-" + tenantCode + "-" + year + "-" + String.format("%02d", month) + subjectPart + "." + suffix;
        if (isExcel(format)) {
            return new LedgerFileResponse(fileName, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", LedgerXlsxSupport.toBase64Workbook(rows));
        }
        return new LedgerFileResponse(fileName, "text/csv;charset=utf-8", csvRows(rows));
    }

    public LedgerFileResponse export(
        String tenantCode,
        int year,
        int month,
        String ledgerType,
        String subjectCode,
        String format
    ) {
        return export(tenantCode, year, month, ledgerType, subjectCode, null, null, format, false);
    }

    private List<List<String>> exportRows(
        String tenantCode,
        int year,
        int month,
        String ledgerType,
        String subjectCode,
        String dimensionCode,
        String dimensionValueCode,
        boolean includeUnposted,
        Integer startMonth,
        Integer endMonth
    ) {
        return exportRows(tenantCode, year, month, ledgerType, subjectCode, dimensionCode, dimensionValueCode, includeUnposted, startMonth, endMonth, false);
    }

    private List<List<String>> exportRows(
        String tenantCode,
        int year,
        int month,
        String ledgerType,
        String subjectCode,
        String dimensionCode,
        String dimensionValueCode,
        boolean includeUnposted,
        Integer startMonth,
        Integer endMonth,
        boolean showChildLedgers
    ) {
        return switch (normalizeLedgerType(ledgerType)) {
            case "trial-balance" -> trialBalanceRows(tenantCode, year, month, dimensionCode, dimensionValueCode,
                startMonth, endMonth, AccountingBusinessAction.LEDGER_EXPORT);
            case "general" -> generalRows(tenantCode, year, month, requiredSubjectCode(subjectCode), includeUnposted,
                dimensionCode, dimensionValueCode, startMonth, endMonth, showChildLedgers,
                AccountingBusinessAction.LEDGER_EXPORT);
            case "detail" -> detailRows(tenantCode, year, month, requiredSubjectCode(subjectCode), dimensionCode,
                dimensionValueCode, AccountingBusinessAction.LEDGER_EXPORT);
            case "cash-bank-journal" -> journalRows(tenantCode, year, month, dimensionCode, dimensionValueCode,
                AccountingBusinessAction.LEDGER_EXPORT);
            default -> throw new BusinessException(5602, "不支持的账簿导出类型", HttpStatus.BAD_REQUEST);
        };
    }

    private List<List<String>> trialBalanceRows(String tenantCode, int year, int month) {
        return trialBalanceRows(tenantCode, year, month, null, null);
    }

    private List<List<String>> trialBalanceRows(String tenantCode, int year, int month, String dimensionCode, String dimensionValueCode) {
        return trialBalanceRows(tenantCode, year, month, dimensionCode, dimensionValueCode, null, null);
    }

    private List<List<String>> trialBalanceRows(
        String tenantCode,
        int year,
        int month,
        String dimensionCode,
        String dimensionValueCode,
        Integer startMonth,
        Integer endMonth
    ) {
        return trialBalanceRows(tenantCode, year, month, dimensionCode, dimensionValueCode,
            startMonth, endMonth, AccountingBusinessAction.LEDGER_BALANCE_VIEW);
    }

    private List<List<String>> trialBalanceRows(
        String tenantCode,
        int year,
        int month,
        String dimensionCode,
        String dimensionValueCode,
        Integer startMonth,
        Integer endMonth,
        AccountingBusinessAction voucherReadAction
    ) {
        TrialBalanceResponse result = trialBalanceInternal(tenantCode, year, month, dimensionCode,
            dimensionValueCode, startMonth, endMonth, null, voucherReadAction);
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("科目编码", "科目名称", "科目类别", "方向", "期初借方", "期初贷方", "本期借方", "本期贷方", "期末借方", "期末贷方"));
        for (LedgerBalanceRowResponse row : result.rows()) {
            rows.add(List.of(
                row.subjectCode(),
                row.subjectName(),
                row.category(),
                row.direction(),
                moneyText(row.openingDebit()),
                moneyText(row.openingCredit()),
                moneyText(row.periodDebit()),
                moneyText(row.periodCredit()),
                moneyText(row.closingDebit()),
                moneyText(row.closingCredit())
            ));
        }
        return rows;
    }

    private List<List<String>> generalRows(String tenantCode, int year, int month, String subjectCode) {
        return generalRows(tenantCode, year, month, subjectCode, false);
    }

    private List<List<String>> generalRows(String tenantCode, int year, int month, String subjectCode, boolean includeUnposted) {
        return generalRows(tenantCode, year, month, subjectCode, includeUnposted, null, null);
    }

    private List<List<String>> generalRows(
        String tenantCode,
        int year,
        int month,
        String subjectCode,
        boolean includeUnposted,
        String dimensionCode,
        String dimensionValueCode
    ) {
        return generalRows(tenantCode, year, month, subjectCode, includeUnposted, dimensionCode, dimensionValueCode, null, null);
    }

    private List<List<String>> generalRows(
        String tenantCode,
        int year,
        int month,
        String subjectCode,
        boolean includeUnposted,
        String dimensionCode,
        String dimensionValueCode,
        Integer startMonth,
        Integer endMonth
    ) {
        return generalRows(tenantCode, year, month, subjectCode, includeUnposted, dimensionCode, dimensionValueCode, startMonth, endMonth, false);
    }

    private List<List<String>> generalRows(
        String tenantCode,
        int year,
        int month,
        String subjectCode,
        boolean includeUnposted,
        String dimensionCode,
        String dimensionValueCode,
        Integer startMonth,
        Integer endMonth,
        boolean showChildLedgers
    ) {
        return generalRows(tenantCode, year, month, subjectCode, includeUnposted, dimensionCode,
            dimensionValueCode, startMonth, endMonth, showChildLedgers,
            AccountingBusinessAction.LEDGER_GENERAL_VIEW);
    }

    private List<List<String>> generalRows(
        String tenantCode,
        int year,
        int month,
        String subjectCode,
        boolean includeUnposted,
        String dimensionCode,
        String dimensionValueCode,
        Integer startMonth,
        Integer endMonth,
        boolean showChildLedgers,
        AccountingBusinessAction voucherReadAction
    ) {
        GeneralLedgerResponse result = generalLedgerInternal(tenantCode, year, month, subjectCode, includeUnposted,
            dimensionCode, dimensionValueCode, startMonth, endMonth, showChildLedgers, null, voucherReadAction);
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("账簿口径", result.basis()));
        rows.add(List.of("年度", "期间", "科目编码", "科目名称", "期初方向", "期初余额", "本期借方", "本期贷方", "本年累计借方", "本年累计贷方", "期末方向", "期末余额"));
        for (GeneralLedgerRowResponse row : result.rows()) {
            rows.add(List.of(
                String.valueOf(row.year()),
                row.month() + "月",
                row.subjectCode(),
                row.subjectName(),
                row.openingDirection(),
                moneyText(row.openingBalance()),
                moneyText(row.periodDebit()),
                moneyText(row.periodCredit()),
                moneyText(row.yearDebit()),
                moneyText(row.yearCredit()),
                row.closingDirection(),
                moneyText(row.closingBalance())
            ));
        }
        return rows;
    }

    private List<List<String>> detailRows(String tenantCode, int year, int month, String subjectCode) {
        return detailRows(tenantCode, year, month, subjectCode, null, null);
    }

    private List<List<String>> detailRows(
        String tenantCode,
        int year,
        int month,
        String subjectCode,
        String dimensionCode,
        String dimensionValueCode
    ) {
        return detailRows(tenantCode, year, month, subjectCode, dimensionCode, dimensionValueCode,
            AccountingBusinessAction.LEDGER_DETAIL_VIEW);
    }

    private List<List<String>> detailRows(
        String tenantCode,
        int year,
        int month,
        String subjectCode,
        String dimensionCode,
        String dimensionValueCode,
        AccountingBusinessAction voucherReadAction
    ) {
        DetailLedgerResponse result = detailLedger(tenantCode, year, month, subjectCode, dimensionCode,
            dimensionValueCode, null, null, voucherReadAction);
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("凭证日期", "内部编号", "正式编号", "科目编码", "科目名称", "摘要", "借方金额", "贷方金额", "余额"));
        for (LedgerEntryRowResponse row : result.rows()) {
            rows.add(entryExportRow(row));
        }
        return rows;
    }

    private List<List<String>> journalRows(String tenantCode, int year, int month) {
        return journalRows(tenantCode, year, month, null, null);
    }

    private List<List<String>> journalRows(
        String tenantCode,
        int year,
        int month,
        String dimensionCode,
        String dimensionValueCode
    ) {
        return journalRows(tenantCode, year, month, dimensionCode, dimensionValueCode,
            AccountingBusinessAction.LEDGER_JOURNAL_VIEW);
    }

    private List<List<String>> journalRows(
        String tenantCode,
        int year,
        int month,
        String dimensionCode,
        String dimensionValueCode,
        AccountingBusinessAction voucherReadAction
    ) {
        List<LedgerEntryRowResponse> ledgerRows = entryRows(tenantCode, year, month,
            entry -> isCashOrBank(entry.subjectCode()),
            dimensionCode, dimensionValueCode, voucherReadAction);
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("凭证日期", "内部编号", "正式编号", "科目编码", "科目名称", "摘要", "借方金额", "贷方金额", "余额"));
        for (LedgerEntryRowResponse row : ledgerRows) {
            rows.add(entryExportRow(row));
        }
        return rows;
    }

    private List<String> entryExportRow(LedgerEntryRowResponse row) {
        return List.of(
            row.voucherDate().toString(),
            row.internalNo(),
            row.formalNo(),
            row.subjectCode(),
            row.subjectName(),
            row.summary(),
            moneyText(row.debitAmount()),
            moneyText(row.creditAmount()),
            moneyText(row.balance())
        );
    }

    private String requiredSubjectCode(String subjectCode) {
        if (subjectCode == null || subjectCode.isBlank()) {
            throw new BusinessException(5603, "请选择导出的科目", HttpStatus.BAD_REQUEST);
        }
        return subjectCode;
    }

    private String normalizeLedgerType(String ledgerType) {
        return ledgerType == null || ledgerType.isBlank() ? "trial-balance" : ledgerType.trim();
    }

    private boolean isExcel(String format) {
        return "xlsx".equalsIgnoreCase(format) || "excel".equalsIgnoreCase(format);
    }

    private String csvRows(List<List<String>> rows) {
        return rows.stream()
            .map(row -> row.stream().map(this::csvCell).reduce((left, right) -> left + "," + right).orElse(""))
            .reduce((left, right) -> left + "\n" + right)
            .orElse("");
    }

    private String csvCell(String value) {
        String safe = value == null ? "" : value;
        if (safe.contains(",") || safe.contains("\"") || safe.contains("\n") || safe.contains("\r")) {
            return "\"" + safe.replace("\"", "\"\"") + "\"";
        }
        return safe;
    }

    private String moneyText(BigDecimal value) {
        return value == null ? "—" : money(value).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private List<LedgerEntryRowResponse> entryRows(
        String tenantCode,
        int year,
        int month,
        java.util.function.Predicate<VoucherEntryResponse> entryFilter,
        String dimensionCode,
        String dimensionValueCode,
        AccountingBusinessAction voucherReadAction
    ) {
        return withLedgerReadScope(tenantCode, year, voucherReadAction, null, scope -> entryRowsInScope(
            tenantCode, year, month, entryFilter, dimensionCode, dimensionValueCode, scope));
    }

    private List<LedgerEntryRowResponse> entryRowsInScope(
        String tenantCode,
        int year,
        int month,
        java.util.function.Predicate<VoucherEntryResponse> entryFilter,
        String dimensionCode,
        String dimensionValueCode,
        AccountingBusinessReadScope businessScope
    ) {
        var opening = ledgerOpening(tenantCode, year, month <= 0 ? null : month,
            dimensionCode, dimensionValueCode, null, businessScope);
        int coveredEnd = requireLedgerPeriods(opening, Math.max(1, month), month <= 0 ? 12 : month, month <= 0);
        var vouchers = requireLedgerOpening(vouchersForLedger(tenantCode, year, coveredEnd, false, null, businessScope), opening, coveredEnd);
        var auxiliary = ledgerAuxiliarySelection(businessScope, dimensionCode, dimensionValueCode);
        return projectedEntryRowsFromSource(month, 1, entry -> entryFilter.test(entry)
            ? projectAuxiliary(entry, dimensionCode, dimensionValueCode, auxiliary) : null, opening, vouchers, null);
    }

    private List<LedgerEntryRowResponse> projectedEntryRowsFromSource(int month, int firstMonth,
        Function<VoucherEntryResponse, VoucherEntryResponse> project, LedgerOpening opening, List<VoucherResponse> vouchers, QueryRange range) {
        Map<String, BigDecimal> runningBalances = new LinkedHashMap<>();
        for (var row : opening.rows()) {
            runningBalances.putIfAbsent(row.subjectCode(), money(row.debitAmount()).subtract(money(row.creditAmount())));
        }
        List<LedgerEntryRowResponse> rows = new ArrayList<>();
        for (VoucherResponse voucher : vouchers.stream().sorted(VOUCHER_ORDER).toList()) {
            if (afterEnd(voucher, range)) continue;
            int sequence = 0;
            for (var raw : voucher.entries()) {
                sequence++;
                var entry = project.apply(raw);
                if (entry == null) continue;
                BigDecimal carry = runningBalances.getOrDefault(entry.subjectCode(), ZERO);
                BigDecimal nextBalance = carry.add(money(entry.debitAmount())).subtract(money(entry.creditAmount()));
                runningBalances.put(entry.subjectCode(), nextBalance);
                if (voucher.month() >= firstMonth && (month <= 0 || voucher.month() == month) && !beforeStart(voucher, range)) {
                    rows.add(ledgerEntryRow(voucher, entry, sequence, nextBalance, opening));
                }
            }
        }
        return List.copyOf(rows);
    }

    private LedgerEntryRowResponse ledgerEntryRow(VoucherResponse voucher, VoucherEntryResponse entry, int sequence,
        BigDecimal balance, LedgerOpening opening) {
        var period = opening.periods().get(voucher.month());
        return new LedgerEntryRowResponse(voucher.voucherId(), voucher.internalNo(), voucher.formalNo(), voucher.voucherDate(),
            entry.subjectCode(), entry.subjectName(), entry.summary(), money(entry.debitAmount()), money(entry.creditAmount()),
            balance, entry.entryId(), sequence, period == null ? null : period.id(), voucher.status());
    }

    private static boolean beforeStart(VoucherResponse voucher, QueryRange range) {
        return range != null && voucher.voucherDate().isBefore(range.startDate());
    }

    private static boolean afterEnd(VoucherResponse voucher, QueryRange range) {
        return range != null && voucher.voucherDate().isAfter(range.endDate());
    }

    private boolean hasAuxiliaryFilter(String dimensionCode, String dimensionValueCode) {
        boolean hasDimension = dimensionCode != null && !dimensionCode.isBlank();
        boolean hasValue = dimensionValueCode != null && !dimensionValueCode.isBlank();
        if (hasValue && !hasDimension) throw new BusinessException(400101, "辅助值须指定所属维度", HttpStatus.BAD_REQUEST);
        return hasDimension;
    }

    private boolean matchesAuxiliary(VoucherEntryResponse entry, String dimensionCode, String dimensionValueCode) {
        if (!hasAuxiliaryFilter(dimensionCode, dimensionValueCode)) {
            return true;
        }
        if (entry.auxiliaries() == null) {
            throw new BusinessException(409104, "账簿分录的辅助分配来源缺失", HttpStatus.CONFLICT);
        }
        String selectedDimension = dimensionCode.trim();
        String selectedValue = dimensionValueCode == null || dimensionValueCode.isBlank() ? null : dimensionValueCode.trim();
        var dimensions = new java.util.HashSet<String>();
        boolean selected = false;
        for (VoucherEntryAuxiliaryResponse auxiliary : entry.auxiliaries()) {
            if (auxiliary == null || auxiliary.dimCode() == null || auxiliary.dimCode().isBlank()
                || auxiliary.valueCode() == null || auxiliary.valueCode().isBlank() || !dimensions.add(auxiliary.dimCode())) {
                throw new BusinessException(409104, "账簿分录缺少可核实的完整辅助组合", HttpStatus.CONFLICT);
            }
            selected |= selectedDimension.equals(auxiliary.dimCode())
                && (selectedValue == null || selectedValue.equals(auxiliary.valueCode()));
        }
        return selected;
    }

    private VoucherEntryResponse projectAuxiliary(VoucherEntryResponse entry, String dimensionCode,
        String dimensionValueCode, AuxiliarySelection auxiliary) {
        if (!hasAuxiliaryFilter(dimensionCode, dimensionValueCode)) return entry;
        if (auxiliary != null && auxiliary.emptyGroup()) return null;
        if (entry.combinations() == null) {
            if (auxiliary != null && auxiliary.stableValueRequired()) {
                if (matchesAuxiliary(entry, dimensionCode, null)) {
                    throw generalSourceMissing("账簿旧凭证缺少所选维度的稳定组合身份");
                }
                return null;
            }
            return matchesAuxiliary(entry, dimensionCode, dimensionValueCode) ? entry : null;
        }
        if (auxiliary == null) throw generalSourceMissing("辅助组合查询缺少已核稳定维度");
        String typeId = auxiliary.dimension().dimCode();
        String valueId = auxiliary.value() == null ? null : auxiliary.value().valueId();
        var selected = entry.combinations().stream().filter(combination -> combination.items().stream()
            .anyMatch(item -> typeId.equals(item.dimTypeId()) && (auxiliary.group() == null
                ? valueId == null || valueId.equals(item.valueId()) : auxiliary.group().valueGroups().containsKey(item.valueId())))).toList();
        if (selected.isEmpty()) return null;
        BigDecimal debit = selected.stream().map(com.fms.voucher.VoucherEntryCombination::debit).reduce(ZERO, BigDecimal::add);
        BigDecimal credit = selected.stream().map(com.fms.voucher.VoucherEntryCombination::credit).reduce(ZERO, BigDecimal::add);
        return new VoucherEntryResponse(entry.entryId(), entry.lineNo(), entry.subjectCode(), entry.subjectName(),
            entry.summary(), debit, credit, entry.auxiliaries(), entry.cashFlowItemKey(), entry.sourceLineNo(),
            entry.sourceAggregationKey(), entry.sourceRuleEntrySequence(), entry.sourceLineNos(), selected);
    }

    private List<VoucherResponse> vouchersForLedger(String tenantCode, int year, int throughMonth, boolean includeUnposted,
        ExternalAccountingBusinessReadScope externalScope, AccountingBusinessReadScope businessScope) {
        if (externalScope != null) {
            if (businessScope != null || year != externalScope.getYear()
                || tenantCode == null || !tenantCode.equals(externalScope.getTenantCode())) {
                throw new TenantLifecycleFenceException("账簿外部读取作用域与请求不一致");
            }
            return voucherService.listForExternal(externalScope, year, null).stream().filter(this::isPosted).toList();
        }
        if (businessScope != null) {
            requireLedgerScope(businessScope, tenantCode, year);
            return voucherService.listForLedger(businessScope, year, throughMonth, includeUnposted);
        }
        if (routes != null) throw new TenantLifecycleFenceException("账簿凭证读取作用域缺失");
        return voucherService.list(tenantCode, year, null).stream()
            .filter(voucher -> isPosted(voucher) || includeUnposted
                && ("草稿".equals(voucher.status()) || "待复核".equals(voucher.status()) || "已审核".equals(voucher.status())))
            .toList();
    }

    private boolean isPosted(VoucherResponse voucher) {
        return POSTED_STATUS.equals(voucher.status());
    }

    private boolean isCashOrBank(String subjectCode) {
        return subjectCode != null && (subjectCode.startsWith("1001") || subjectCode.startsWith("1002"));
    }

    private LedgerOpening ledgerOpening(String tenantCode, int year, Integer requestedStart,
        String dimensionCode, String dimensionValueCode,
        ExternalAccountingBusinessReadScope externalScope, AccountingBusinessReadScope businessScope) {
        return ledgerOpening(tenantCode, year, requestedStart, dimensionCode, dimensionValueCode, externalScope, businessScope,
            false, LedgerAuxiliaryMatch.BY_CODE, Set.of());
    }

    private LedgerOpening ledgerOpening(String tenantCode, int year, Integer requestedStart,
        String dimensionCode, String dimensionValueCode, ExternalAccountingBusinessReadScope externalScope,
        AccountingBusinessReadScope businessScope, boolean requireCurrentVersion, LedgerAuxiliaryMatch auxiliaryMatch,
        Set<String> stableValueIds) {
        if (externalScope != null) {
            if (businessScope != null || year != externalScope.getYear()
                || tenantCode == null || !tenantCode.equals(externalScope.getTenantCode())) {
                throw new TenantLifecycleFenceException("账簿外部期初读取作用域与请求不一致");
            }
            if (hasAuxiliaryFilter(dimensionCode, dimensionValueCode)) {
                throw generalSourceMissing("账簿外部期初缺少可核实的辅助分配来源");
            }
            return new LedgerOpening(initialBalanceService.listForExternal(externalScope, year).rows());
        }
        if (businessScope != null) {
            requireLedgerScope(businessScope, tenantCode, year);
            boolean auxiliary = hasAuxiliaryFilter(dimensionCode, dimensionValueCode);
            return initialBalanceService.openingForLedger(businessScope, requestedStart,
                auxiliary ? dimensionCode.trim() : null,
                dimensionValueCode == null || dimensionValueCode.isBlank() ? null : dimensionValueCode.trim(),
                requireCurrentVersion, auxiliaryMatch, stableValueIds);
        }
        if (routes != null) throw new TenantLifecycleFenceException("账簿期初读取作用域缺失");
        return new LedgerOpening(initialBalanceService.listForLedgerGeneral(tenantCode, year).rows());
    }

    private int requireLedgerPeriods(LedgerOpening opening, int requestedStart, int requestedEnd, boolean implicitEnd) {
        if (opening.month() == null) return requestedEnd;
        int end = implicitEnd ? java.util.Collections.max(opening.periods().keySet()) : requestedEnd;
        if (end < opening.month()) {
            throw new BusinessException(409104, "所选范围缺少启用期间以前的账簿来源", HttpStatus.CONFLICT);
        }
        if (end < requestedStart) {
            throw new BusinessException(409104, "所选起始月份没有可核实的会计期间", HttpStatus.CONFLICT);
        }
        for (int month = opening.month(); month <= end; month++) {
            if (!opening.periods().containsKey(month)) {
                throw new BusinessException(409104, "账簿缺少第 " + month + " 月的会计期间来源", HttpStatus.CONFLICT);
            }
        }
        return end;
    }

    private List<VoucherResponse> requireLedgerOpening(List<VoucherResponse> vouchers, LedgerOpening opening, int end) {
        var selected = vouchers.stream().filter(voucher -> voucher.month() <= end).toList();
        if (opening.month() == null) return selected;
        var voucherIds = new java.util.HashSet<Long>();
        var entryIds = new java.util.HashSet<Long>();
        for (VoucherResponse voucher : selected) {
            if (voucher.month() < opening.month()) {
                throw new BusinessException(409104, "启用期间以前的凭证缺少经核实的迁移衔接", HttpStatus.CONFLICT);
            }
            var period = opening.periods().get(voucher.month());
            var date = voucher.voucherDate();
            if (period == null || date == null || date.isBefore(period.startDate()) || date.isAfter(period.endDate())) {
                throw new BusinessException(409104, "账簿凭证的日期与会计期间不一致", HttpStatus.CONFLICT);
            }
            String number = voucher.formalNo() == null || voucher.formalNo().isBlank() ? voucher.internalNo() : voucher.formalNo();
            if (voucher.voucherId() <= 0 || !voucherIds.add(voucher.voucherId()) || number == null || number.isBlank()
                || voucher.entries() == null || voucher.entries().isEmpty()) {
                throw new BusinessException(409104, "账簿凭证缺少稳定编号或已核分录", HttpStatus.CONFLICT);
            }
            for (VoucherEntryResponse entry : voucher.entries()) {
                if (entry.entryId() <= 0 || entry.lineNo() <= 0 || !entryIds.add(entry.entryId())) {
                    throw new BusinessException(409104, "账簿分录身份或序号无法核实", HttpStatus.CONFLICT);
                }
            }
        }
        return selected;
    }

    private static LedgerNumberKey ledgerNumber(VoucherResponse voucher) {
        String number = voucher.formalNo() == null || voucher.formalNo().isBlank() ? voucher.internalNo() : voucher.formalNo();
        if (number == null) number = "";
        int split = number.lastIndexOf('-') + 1;
        String tail = number.substring(split);
        return tail.matches("[0-9]+")
            ? new LedgerNumberKey(number.substring(0, split), new java.math.BigInteger(tail))
            : new LedgerNumberKey(number, java.math.BigInteger.ZERO);
    }

    private record LedgerNumberKey(String prefix, java.math.BigInteger sequence) implements Comparable<LedgerNumberKey> {
        @Override public int compareTo(LedgerNumberKey other) {
            int order = prefix.compareTo(other.prefix);
            return order == 0 ? sequence.compareTo(other.sequence) : order;
        }
    }

    private BigDecimal openingBalance(List<InitialBalanceRowResponse> balances, java.util.Set<String> subjectCodes) {
        // 06当前主档只含末级事实；父显示行已汇总，不能再次相加或按编码前缀猜成员。
        return balances.stream().filter(InitialBalanceRowResponse::leaf)
            .filter(row -> subjectCodes.contains(row.subjectCode()))
            .map(row -> money(row.debitAmount()).subtract(money(row.creditAmount())))
            .reduce(ZERO, BigDecimal::add);
    }

    private void requireLedgerScope(AccountingBusinessReadScope scope, String tenantCode, int year) {
        if (scope == null || tenantCode == null || !tenantCode.equals(scope.getTenantCode())
            || year != scope.getYear()) {
            throw new TenantLifecycleFenceException("账簿请求与可信读取作用域不一致");
        }
    }

    private <T> T withLedgerReadScope(String tenantCode, int year, AccountingBusinessAction action,
        ExternalAccountingBusinessReadScope externalScope,
        Function<AccountingBusinessReadScope, T> operation) {
        if (externalScope != null) {
            if (action != null || tenantCode == null || !tenantCode.equals(externalScope.getTenantCode())
                || year != externalScope.getYear()) {
                throw new TenantLifecycleFenceException("账簿外部读取作用域与请求不一致");
            }
            return operation.apply(null);
        }
        if (routes == null) {
            if (action == null) throw new TenantLifecycleFenceException("账簿读取动作缺失");
            return operation.apply(null);
        }
        if (action == null) throw new TenantLifecycleFenceException("账簿读取动作缺失");
        var route = routes.currentView();
        // 请求越企业先拒绝；可信路由隔离异常仍传播，不进入年度取数。
        if (!Objects.equals(tenantCode, route.getTenantCode())) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
        var trustedYear = routes.resolveAccountingBusinessYear(route, action, year);
        try (AccountingBusinessReadScope scope = routes.currentAccountingBusinessRead(route, action, trustedYear)) {
            requireLedgerScope(scope, tenantCode, year);
            return operation.apply(scope);
        }
    }

    private ExternalAccountingBusinessReadScope externalReadScope(int year, String tenantCode) {
        if (routes == null) throw new IllegalStateException("账簿外部固定读取路由未初始化");
        Object principal = SecurityContextHolder.getContext().getAuthentication() == null ? null
            : SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        if (!(principal instanceof ExternalApiPrincipal externalPrincipal)
            || !tenantCode.equals(externalPrincipal.tenantCode())) {
            throw new BusinessException(4801, "外部接口鉴权失败", HttpStatus.UNAUTHORIZED);
        }
        return routes.currentExternalAccountingBusinessRead(externalPrincipal, year);
    }

    private Map<String, AccountingSubjectResponse> subjectsByCode(String tenantCode, int year,
        ExternalAccountingBusinessReadScope externalScope, AccountingBusinessReadScope businessScope) {
        List<AccountingSubjectResponse> rows;
        if (externalScope != null) {
            if (businessScope != null || year != externalScope.getYear()
                || tenantCode == null || !tenantCode.equals(externalScope.getTenantCode())) {
                throw new TenantLifecycleFenceException("账簿外部科目读取作用域与请求不一致");
            }
            rows = subjectService.findExternalBusinessSubjects(externalScope);
        } else if (businessScope != null) {
            requireLedgerScope(businessScope, tenantCode, year);
            rows = subjectService.findBusinessSubjects(businessScope);
        } else {
            if (routes != null) throw new TenantLifecycleFenceException("账簿科目读取作用域缺失");
            rows = subjectService.tree(tenantCode, year).subjects();
        }
        return subjectsByCode(rows);
    }

    private Map<String, AccountingSubjectResponse> subjectsByCode(List<AccountingSubjectResponse> rows) {
        Map<String, AccountingSubjectResponse> subjects = new LinkedHashMap<>();
        for (AccountingSubjectResponse subject : rows) {
            if (subjects.putIfAbsent(subject.subjectCode(), subject) != null) {
                throw generalSourceMissing("账簿年度科目编码来源重复");
            }
        }
        return subjects;
    }

    private BalanceAccumulator row(
        Map<String, BalanceAccumulator> rows,
        String subjectCode,
        String subjectName,
        String category,
        String direction
    ) {
        return rows.computeIfAbsent(subjectCode, code -> new BalanceAccumulator(code, subjectName, category, direction));
    }

    private BigDecimal money(BigDecimal value) {
        if (value == null || value.stripTrailingZeros().scale() > 6) {
            throw new BusinessException(409104, "账簿来源金额缺失或精度无法核实", HttpStatus.CONFLICT);
        }
        return value.setScale(Math.max(2, Math.min(6, value.scale())), RoundingMode.UNNECESSARY);
    }

    private String balanceDirection(BigDecimal balance) {
        int comparison = money(balance).compareTo(ZERO);
        return comparison > 0 ? "借" : comparison < 0 ? "贷" : "平";
    }

    private int generalLedgerRangeStart(int month, Integer startMonth) {
        int value = startMonth == null ? (month > 0 ? month : 1) : startMonth;
        if (value < 1 || value > 12) {
            throw new BusinessException(5604, "总账起始期间必须在 1 至 12 月之间", HttpStatus.BAD_REQUEST);
        }
        return value;
    }

    private int generalLedgerRangeEnd(int month, Integer endMonth) {
        int value = endMonth == null ? (month > 0 ? month : 12) : endMonth;
        if (value < 1 || value > 12) {
            throw new BusinessException(5605, "总账结束期间必须在 1 至 12 月之间", HttpStatus.BAD_REQUEST);
        }
        return value;
    }

    private BigDecimal sum(List<LedgerBalanceRowResponse> rows, java.util.function.Function<LedgerBalanceRowResponse, BigDecimal> getter) {
        return rows.stream().map(getter).reduce(ZERO, BigDecimal::add);
    }

    private final class BalanceAccumulator {
        private final String subjectCode;
        private final String subjectName;
        private final String category;
        private final String direction;
        private BigDecimal openingDebit = ZERO;
        private BigDecimal openingCredit = ZERO;
        private BigDecimal periodDebit = ZERO;
        private BigDecimal periodCredit = ZERO;
        private BigDecimal yearDebit = ZERO;
        private BigDecimal yearCredit = ZERO;
        private boolean hasActivity;

        private BalanceAccumulator(String subjectCode, String subjectName, String category, String direction) {
            this.subjectCode = subjectCode;
            this.subjectName = subjectName;
            this.category = category;
            this.direction = direction;
        }

        private boolean hasAmount() {
            return hasActivity || openingDebit.compareTo(ZERO) != 0
                || openingCredit.compareTo(ZERO) != 0
                || periodDebit.compareTo(ZERO) != 0
                || periodCredit.compareTo(ZERO) != 0;
        }

        private LedgerBalanceRowResponse toResponse(boolean yearKnown) {
            BigDecimal opening = openingDebit.subtract(openingCredit);
            BigDecimal net = opening.add(periodDebit).subtract(periodCredit);
            BigDecimal closingDebit = net.compareTo(ZERO) > 0 ? net : ZERO;
            BigDecimal closingCredit = net.compareTo(ZERO) < 0 ? net.abs() : ZERO;
            return new LedgerBalanceRowResponse(
                subjectCode,
                subjectName,
                category,
                direction,
                opening.max(ZERO),
                opening.min(ZERO).negate(),
                periodDebit,
                periodCredit,
                closingDebit,
                closingCredit,
                yearKnown ? yearDebit : null,
                yearKnown ? yearCredit : null
            );
        }
    }

    private static final class GeneralLedgerMovement {
        private boolean hasActivity;
        private BigDecimal debit = ZERO;
        private BigDecimal credit = ZERO;
        private BigDecimal beforeDebit = ZERO;
        private BigDecimal beforeCredit = ZERO;
    }
}
