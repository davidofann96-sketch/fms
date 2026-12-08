package com.fms.fund;

import java.util.List;

public interface FundVoucherRuleRepository {
    long nextRuleId();
    long nextTaskId();
    FundVoucherRule save(FundVoucherRule rule);
    FundVoucherAutomationTask saveTask(FundVoucherAutomationTask task);
    List<FundVoucherRule> findRules(String tenantCode);
    List<FundVoucherAutomationTask> findTasks(String tenantCode);
    List<String> findAutomaticTenants();
}
