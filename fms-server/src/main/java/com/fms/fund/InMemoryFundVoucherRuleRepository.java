package com.fms.fund;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!test")
public class InMemoryFundVoucherRuleRepository implements FundVoucherRuleRepository {
    private final Map<Long, FundVoucherRule> rules = new LinkedHashMap<>();
    private final Map<Long, FundVoucherAutomationTask> tasks = new LinkedHashMap<>();
    private long ruleSequence;
    private long taskSequence;
    public synchronized long nextRuleId() { return ++ruleSequence; }
    public synchronized long nextTaskId() { return ++taskSequence; }
    public synchronized FundVoucherRule save(FundVoucherRule rule) {
        ruleSequence = Math.max(ruleSequence, rule.ruleId()); rules.put(rule.ruleId(), rule); return rule;
    }
    public synchronized FundVoucherAutomationTask saveTask(FundVoucherAutomationTask task) {
        taskSequence = Math.max(taskSequence, task.taskId()); tasks.put(task.taskId(), task); return task;
    }
    public synchronized List<FundVoucherRule> findRules(String tenantCode) {
        return new ArrayList<>(rules.values().stream().filter(rule -> rule.tenantCode().equals(tenantCode)).toList());
    }
    public synchronized List<FundVoucherAutomationTask> findTasks(String tenantCode) {
        return new ArrayList<>(tasks.values().stream().filter(task -> task.tenantCode().equals(tenantCode)).toList());
    }
    public synchronized List<String> findAutomaticTenants() {
        return rules.values().stream().filter(FundVoucherRule::enabled).filter(FundVoucherRule::automatic)
            .map(FundVoucherRule::tenantCode).distinct().toList();
    }
}
