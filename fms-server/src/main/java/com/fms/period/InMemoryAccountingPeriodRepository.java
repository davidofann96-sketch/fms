package com.fms.period;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!test")
class InMemoryAccountingPeriodRepository implements AccountingPeriodRepository {
    private final Map<String, AccountingPeriodRecord> periods = new LinkedHashMap<>();
    private final Map<String, CarryForwardRuleRecord> rules = new LinkedHashMap<>();
    private final Map<String, String> enabledPeriods = new LinkedHashMap<>();

    @Override
    public synchronized AccountingPeriodRecord save(AccountingPeriodRecord record) {
        periods.put(record.id(), record);
        return record;
    }

    @Override
    public synchronized Optional<AccountingPeriodRecord> find(String id) {
        return Optional.ofNullable(periods.get(id));
    }

    @Override
    public synchronized List<AccountingPeriodRecord> findByTenantAndYear(String tenantCode, int year) {
        return periods.values().stream()
            .filter(period -> period.tenantCode().equals(tenantCode) && period.year() == year)
            .sorted(Comparator.comparingInt(AccountingPeriodRecord::month))
            .toList();
    }

    @Override
    public synchronized List<AccountingPeriodRecord> findByTenant(String tenantCode) {
        return periods.values().stream()
            .filter(period -> period.tenantCode().equals(tenantCode))
            .sorted(Comparator.comparingInt(AccountingPeriodRecord::year).thenComparingInt(AccountingPeriodRecord::month))
            .toList();
    }

    @Override
    public synchronized boolean isAccountClosed(String tenantCode, int year, int month) {
        return periods.values().stream().anyMatch(period ->
            period.tenantCode().equals(tenantCode)
                && period.year() == year
                && period.month() == month
                && "已结账".equals(period.status())
        );
    }

    @Override
    public synchronized void delete(String id) {
        periods.remove(id);
    }

    @Override
    public synchronized Optional<String> findEnabledPeriodId(String tenantCode, int year) {
        return Optional.ofNullable(enabledPeriods.get(yearKey(tenantCode, year)));
    }

    @Override
    public synchronized void saveEnabledPeriodId(String tenantCode, int year, String periodId) {
        enabledPeriods.put(yearKey(tenantCode, year), periodId);
    }

    @Override
    public synchronized CarryForwardRuleRecord saveRule(CarryForwardRuleRecord record) {
        rules.put(ruleKey(record.tenantCode(), record.ruleCode()), record);
        return record;
    }

    @Override
    public synchronized Optional<CarryForwardRuleRecord> findRule(String tenantCode, String ruleCode) {
        return Optional.ofNullable(rules.get(ruleKey(tenantCode, ruleCode)));
    }

    @Override
    public synchronized List<CarryForwardRuleRecord> findRules(String tenantCode) {
        return rules.values().stream()
            .filter(rule -> rule.tenantCode().equals(tenantCode))
            .sorted(Comparator.comparing(CarryForwardRuleRecord::ruleCode))
            .toList();
    }

    @Override
    public synchronized void deleteRule(String tenantCode, String ruleCode) {
        rules.remove(ruleKey(tenantCode, ruleCode));
    }

    @Override
    public synchronized void clear() {
        periods.clear();
        rules.clear();
        enabledPeriods.clear();
    }

    private String ruleKey(String tenantCode, String ruleCode) {
        return tenantCode + ":" + ruleCode;
    }

    private String yearKey(String tenantCode, int year) {
        return tenantCode + ":" + year;
    }
}
