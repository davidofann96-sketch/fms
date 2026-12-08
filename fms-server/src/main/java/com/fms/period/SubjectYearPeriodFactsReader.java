package com.fms.period;

import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.SubjectReferenceReadScope;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.List;
import org.springframework.stereotype.Service;

/** 为科目年度启用提供本企实际期间与结转配置，执行和关账历史由各写入工单另行证明。 */
@Service
public final class SubjectYearPeriodFactsReader {
    private final AccountingPeriodMapper mapper;
    private final TenantTableRouteService routes;

    public SubjectYearPeriodFactsReader(AccountingPeriodMapper mapper, TenantTableRouteService routes) {
        this.mapper = mapper;
        this.routes = routes;
    }

    public record PeriodFact(String id, int month, LocalDate startDate, LocalDate endDate, String status) {}
    public enum CarryRuleYearOverlap { OVERLAPS, DOES_NOT_OVERLAP, UNKNOWN }
    public record CarryRuleVersion(long ruleId, long versionId, long versionNo, LocalDate validFrom, LocalDate validTo) {}
    public record CurrentCarryRule(String ruleCode, String sourceScope, String targetSubjectCode,
        String direction, String frequency, String voucherMode, Boolean enabled, Boolean systemPreset,
        CarryRuleVersion boundVersion, CarryRuleYearOverlap yearOverlap) {}
    public record YearFacts(int year, List<PeriodFact> periods, String enabledPeriodId,
        List<CurrentCarryRule> currentTenantRules) {}

    public YearFacts read(SubjectReferenceReadScope parent, int year) {
        if (year < 1 || year > 9999) throw unavailable();
        try (var scope = routes.currentSubjectYearPeriodFacts(parent)) {
            var periods = mapper.findPeriodRowsByYear(scope, year);
            var anchor = mapper.findPeriodEnabledRow(scope, year);
            var rules = mapper.findSubjectYearCarryRules(scope);
            if (periods == null || rules == null) throw unavailable();

            var knownIds = new HashSet<String>();
            var knownMonths = new HashSet<Integer>();
            var periodFacts = periods.stream().map(period -> {
                if (period == null || period.getYear() != year || period.getId() == null || period.getId().isBlank()
                    || !knownIds.add(period.getId()) || period.getMonth() < 1 || period.getMonth() > 12
                    || !knownMonths.add(period.getMonth()) || period.getStatus() == null
                    || period.getStartDate() == null || period.getEndDate() == null) throw unavailable();
                return new PeriodFact(period.getId(), period.getMonth(), period.getStartDate(), period.getEndDate(),
                    period.getStatus());
            }).toList();
            if (anchor != null && (anchor.getYear() != year || !knownIds.contains(anchor.getPeriodId()))) {
                throw unavailable();
            }
            var yearStart = LocalDate.of(year, 1, 1);
            var yearEnd = LocalDate.of(year, 12, 31);
            // 有效期交叉只证明日期范围，具体执行资格及年度历史仍各自核验。
            var ruleFacts = rules.stream().map(rule -> {
                if (rule == null || rule.getRuleCode() == null || rule.getRuleCode().isBlank()) throw unavailable();
                var version = readBoundVersion(rule);
                return new CurrentCarryRule(rule.getRuleCode(), rule.getSourceScope(), rule.getTargetSubjectCode(),
                    rule.getDirection(), rule.getFrequency(), rule.getCarryForwardVoucherMode(),
                    rule.getEnabled(), rule.getSystemPreset(), version, yearOverlap(version, yearStart, yearEnd));
            }).toList();
            parent.checkCurrentAction();
            return new YearFacts(year, periodFacts, anchor == null ? null : anchor.getPeriodId(), ruleFacts);
        }
    }

    private static CarryRuleYearOverlap yearOverlap(CarryRuleVersion version, LocalDate yearStart, LocalDate yearEnd) {
        if (version == null) return CarryRuleYearOverlap.UNKNOWN;
        boolean outside = version.validFrom().isAfter(yearEnd)
            || (version.validTo() != null && version.validTo().isBefore(yearStart));
        return outside ? CarryRuleYearOverlap.DOES_NOT_OVERLAP : CarryRuleYearOverlap.OVERLAPS;
    }

    private static CarryRuleVersion readBoundVersion(CarryForwardRuleRow rule) {
        if (!(rule instanceof AccountingPeriodMapper.SubjectYearCarryRuleRow row) || row.getRuleId() == null
            || row.getVersionId() == null || row.getVersionNo() == null || row.getValidFrom() == null) return null;
        // 保留 MySQL 历史非法日期为未证，不能让驱动把非法上限转换成开放区间。
        try {
            var from = LocalDate.parse(row.getValidFrom());
            var to = row.getValidTo() == null ? null : LocalDate.parse(row.getValidTo());
            if (from.getYear() < 1000 || from.getYear() > 9999
                || (to != null && (to.isBefore(from) || to.getYear() > 9999))) return null;
            return new CarryRuleVersion(row.getRuleId(), row.getVersionId(), row.getVersionNo(), from, to);
        } catch (DateTimeParseException invalidDate) {
            return null;
        }
    }

    private static TenantLifecycleFenceException unavailable() {
        return new TenantLifecycleFenceException("科目年度启用的期间来源无法核实");
    }
}
