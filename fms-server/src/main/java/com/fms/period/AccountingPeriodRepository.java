package com.fms.period;

import java.util.List;
import java.util.Optional;

public interface AccountingPeriodRepository {
    AccountingPeriodRecord save(AccountingPeriodRecord record);

    Optional<AccountingPeriodRecord> find(String id);

    List<AccountingPeriodRecord> findByTenantAndYear(String tenantCode, int year);

    List<AccountingPeriodRecord> findByTenant(String tenantCode);

    boolean isAccountClosed(String tenantCode, int year, int month);

    void delete(String id);

    Optional<String> findEnabledPeriodId(String tenantCode, int year);

    void saveEnabledPeriodId(String tenantCode, int year, String periodId);

    CarryForwardRuleRecord saveRule(CarryForwardRuleRecord record);

    Optional<CarryForwardRuleRecord> findRule(String tenantCode, String ruleCode);

    List<CarryForwardRuleRecord> findRules(String tenantCode);

    void deleteRule(String tenantCode, String ruleCode);

    void clear();
}
