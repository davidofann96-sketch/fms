package com.fms.period;

import com.fms.persistence.JdbcJsonStateStore;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

/** test profile 下会计期间、结转规则和启用期间的持久化仓储。 */
@Repository
@Profile("test")
class JdbcAccountingPeriodRepository extends InMemoryAccountingPeriodRepository {
    private static final String PERIOD_NAMESPACE = "accounting-period";
    private static final String RULE_NAMESPACE = "accounting-period-rule";
    private static final String ENABLED_NAMESPACE = "accounting-period-enabled";

    private final JdbcJsonStateStore store;

    JdbcAccountingPeriodRepository(JdbcJsonStateStore store) {
        this.store = store;
    }

    /** 仅供明确的旧仓储恢复夹具；生产构造器和固定表服务不调用。 */
    synchronized void loadLegacyFixture() {
        store.loadAll(PERIOD_NAMESPACE, AccountingPeriodRecord.class).forEach(super::save);
        store.loadAll(RULE_NAMESPACE, CarryForwardRuleRecord.class).forEach(super::saveRule);
        store.loadAll(ENABLED_NAMESPACE, EnabledPeriodState.class)
            .forEach(item -> super.saveEnabledPeriodId(item.tenantCode(), item.year(), item.periodId()));
    }

    @Override
    public synchronized AccountingPeriodRecord save(AccountingPeriodRecord record) {
        store.save(PERIOD_NAMESPACE, record.id(), record);
        return super.save(record);
    }

    @Override
    public synchronized Optional<AccountingPeriodRecord> find(String id) {
        return store.loadByKey(PERIOD_NAMESPACE, id, AccountingPeriodRecord.class);
    }

    @Override
    public synchronized List<AccountingPeriodRecord> findByTenantAndYear(String tenantCode, int year) {
        return periodsForTenant(tenantCode).stream()
            .filter(period -> period.year() == year)
            .sorted(Comparator.comparingInt(AccountingPeriodRecord::month))
            .toList();
    }

    @Override
    public synchronized List<AccountingPeriodRecord> findByTenant(String tenantCode) {
        return periodsForTenant(tenantCode).stream()
            .sorted(Comparator.comparingInt(AccountingPeriodRecord::year)
                .thenComparingInt(AccountingPeriodRecord::month))
            .toList();
    }

    @Override
    public synchronized boolean isAccountClosed(String tenantCode, int year, int month) {
        return findByTenantAndYear(tenantCode, year).stream()
            .anyMatch(period -> period.month() == month && "已结账".equals(period.status()));
    }

    @Override
    public synchronized void delete(String id) {
        store.delete(PERIOD_NAMESPACE, id);
        super.delete(id);
    }

    @Override
    public synchronized Optional<String> findEnabledPeriodId(String tenantCode, int year) {
        return store.loadByKey(ENABLED_NAMESPACE, enabledKey(tenantCode, year), EnabledPeriodState.class)
            .map(EnabledPeriodState::periodId);
    }

    @Override
    public synchronized void saveEnabledPeriodId(String tenantCode, int year, String periodId) {
        store.save(
            ENABLED_NAMESPACE,
            enabledKey(tenantCode, year),
            new EnabledPeriodState(tenantCode, year, periodId)
        );
        super.saveEnabledPeriodId(tenantCode, year, periodId);
    }

    @Override
    public synchronized CarryForwardRuleRecord saveRule(CarryForwardRuleRecord record) {
        store.save(RULE_NAMESPACE, ruleKey(record.tenantCode(), record.ruleCode()), record);
        return super.saveRule(record);
    }

    @Override
    public synchronized Optional<CarryForwardRuleRecord> findRule(String tenantCode, String ruleCode) {
        return store.loadByKey(
            RULE_NAMESPACE,
            ruleKey(tenantCode, ruleCode),
            CarryForwardRuleRecord.class
        );
    }

    @Override
    public synchronized List<CarryForwardRuleRecord> findRules(String tenantCode) {
        return store.loadByTenant(RULE_NAMESPACE, tenantCode, CarryForwardRuleRecord.class).stream()
            .sorted(Comparator.comparing(CarryForwardRuleRecord::ruleCode))
            .toList();
    }

    @Override
    public synchronized void deleteRule(String tenantCode, String ruleCode) {
        store.delete(RULE_NAMESPACE, ruleKey(tenantCode, ruleCode));
        super.deleteRule(tenantCode, ruleCode);
    }

    @Override
    public synchronized void clear() {
        throw new UnsupportedOperationException("会计期间 JDBC 仓储禁止无租户全局清理");
    }

    private List<AccountingPeriodRecord> periodsForTenant(String tenantCode) {
        return store.loadByTenant(PERIOD_NAMESPACE, tenantCode, AccountingPeriodRecord.class);
    }

    private String ruleKey(String tenantCode, String ruleCode) {
        return tenantCode + ":" + ruleCode;
    }

    private String enabledKey(String tenantCode, int year) {
        return tenantCode + ":" + year;
    }

    private record EnabledPeriodState(String tenantCode, int year, String periodId) {}
}
