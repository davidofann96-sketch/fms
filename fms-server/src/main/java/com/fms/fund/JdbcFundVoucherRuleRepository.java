package com.fms.fund;

import com.fms.persistence.JdbcJsonStateStore;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("test")
class JdbcFundVoucherRuleRepository extends InMemoryFundVoucherRuleRepository {
    private static final String RULE_NS = "fund-voucher-rule";
    private static final String TASK_NS = "fund-voucher-task";
    private final JdbcJsonStateStore store;
    JdbcFundVoucherRuleRepository(JdbcJsonStateStore store) {
        this.store = store;
    }
    @Override public synchronized FundVoucherRule save(FundVoucherRule rule) {
        FundVoucherRule saved = super.save(rule); store.save(RULE_NS, Long.toString(saved.ruleId()), saved); return saved;
    }
    @Override public synchronized FundVoucherAutomationTask saveTask(FundVoucherAutomationTask task) {
        FundVoucherAutomationTask saved = super.saveTask(task); store.save(TASK_NS, Long.toString(saved.taskId()), saved); return saved;
    }
}
