package com.fms.voucher;

import com.fms.common.exception.BusinessException;
import com.fms.initialbalance.InitialBalanceCombination;
import com.fms.initialbalance.InitialBalanceMapper;
import com.fms.initialbalance.InitialBalanceService;
import com.fms.period.AccountingPeriodService.InitialBalanceBookkeeping;
import com.fms.subject.AccountingSubjectResponse;
import com.fms.subject.AccountingSubjectService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** 07按08结转专用范围取得06已封存的原始余额与分配事实。 */
@Component
public class CarryForwardOpeningSource {
    private final InitialBalanceService balances;
    private final InitialBalanceMapper mapper;
    private final AccountingSubjectService subjects;

    public CarryForwardOpeningSource(InitialBalanceService balances, InitialBalanceMapper mapper,
        AccountingSubjectService subjects) {
        this.balances = balances;
        this.mapper = mapper;
        this.subjects = subjects;
    }

    /** 与08来源查询共用持有企业排他锁的主事务，固定期初与记账事实的观察边界。 */
    public Snapshot read(AccountingBusinessReadScope scope, int throughMonth) {
        if (scope == null) throw new TenantLifecycleFenceException("期末结转的期初读取范围无效");
        scope.requireCarryForwardFacts();

        // 复用06对封存、借贷、科目版本及组合的验证，只从实际存在的主档取原借贷。
        var verified = balances.openingForLedger(scope, throughMonth, null, null, true);
        if (verified.month() == null) throw missing("所选期间之前没有可核实的已封存期初");
        var period = verified.periods().get(verified.month());
        var bookkeeping = verified.bookkeeping();
        if (period == null || bookkeeping == null) throw missing("已封存期初的建账来源无法核实");
        var bookStart = YearMonth.parse(bookkeeping.bookStartPeriod());
        var openingMonth = YearMonth.of(scope.getYear(), verified.month());
        if (openingMonth.isBefore(bookStart)
            || openingMonth.getYear() == bookStart.getYear() && !openingMonth.equals(bookStart)) {
            throw missing("已封存期初与实际建账起始期间不一致");
        }

        var rows = mapper.findBusinessRecords(scope, period.id());
        var details = mapper.findBusinessDetails(scope, period.id());
        if (rows == null || details == null) throw missing("已封存期初原始记录无法读取");
        var detailBySubject = details.stream().collect(Collectors.groupingBy(row -> row.getSubjectCode(),
            Collectors.mapping(row -> new OpeningDetail(row.getDetailOrdinal(), row.getDimCode(), row.getValueCode(),
                row.getDimensionName(), row.getDimensionValue(), row.getDebitAmount(), row.getCreditAmount(), row.getRemark()),
                Collectors.toList())));
        Map<String, AccountingSubjectResponse> subjectByCode = new HashMap<>();
        for (var subject : subjects.findBusinessSubjects(scope)) {
            if (subjectByCode.putIfAbsent(subject.subjectCode(), subject) != null) {
                throw missing("已封存期初的科目编码出现重复身份");
            }
        }
        var facts = rows.stream().map(row -> {
            var subject = subjectByCode.get(row.getSubjectCode());
            if (subject == null || !scope.getVersionCode().equals(row.getVersionCode())
                || !hasPositiveIdentity(subject.subjectId()) || !hasPositiveIdentity(subject.stableSubjectId())
                || !hasPositiveIdentity(subject.contentRevision())) {
                throw missing("已封存期初的原科目身份或版本无法核实");
            }
            // 封存余额只有借贷金额。币种与原币须另有同范围原始凭据，不能用本币金额替代。
            return new OpeningFact(subject.subjectId(), subject.stableSubjectId(), row.getSubjectCode(), row.getVersionCode(),
                subject.contentRevision(), subject.leaf(), row.getDebitAmount(), row.getCreditAmount(), row.getBalanceDirection(),
                row.getAmountText(), Integer.valueOf(1).equals(row.getDetailsIsNull()),
                detailBySubject.getOrDefault(row.getSubjectCode(), List.of()),
                verified.sourceCombinations().getOrDefault(row.getSubjectCode(), List.of()), null, null);
        }).toList();
        scope.requireCarryForwardFacts();
        return new Snapshot(scope.getTenantCode(), scope.getYear(), period.id(), period.startDate(),
            scope.getVersionCode(), bookkeeping, facts);
    }

    private static boolean hasPositiveIdentity(String value) {
        return value != null && value.matches("[1-9][0-9]*");
    }

    private static BusinessException missing(String message) {
        return new BusinessException(409104, message, HttpStatus.CONFLICT);
    }

    public record Snapshot(String tenantCode, int year, String periodId, LocalDate periodStart, String versionCode,
        InitialBalanceBookkeeping bookkeeping, List<OpeningFact> facts) {
        public Snapshot { facts = List.copyOf(facts); }
    }

    public record OpeningFact(String subjectId, String stableSubjectId, String subjectCode, String subjectVersionCode,
        String subjectContentRevision, boolean leaf, BigDecimal debit, BigDecimal credit, String balanceDirection, String amountText,
        boolean detailsWereNull, List<OpeningDetail> flatDetails, List<InitialBalanceCombination> combinations,
        String currencyCode, BigDecimal originalAmount) {
        public OpeningFact {
            flatDetails = List.copyOf(flatDetails);
            combinations = List.copyOf(combinations);
        }
    }

    public record OpeningDetail(int ordinal, String dimensionCode, String valueCode, String dimensionName,
        String valueName, BigDecimal debit, BigDecimal credit, String remark) {}
}
