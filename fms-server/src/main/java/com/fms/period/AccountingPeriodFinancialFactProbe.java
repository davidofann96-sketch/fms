package com.fms.period;

import com.fms.tenant.TenantFinancialFactProbe;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.TenantArchiveTableReadScope;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 会计期间相关财务事实探针。
 *
 * <p>只把会改变企业财务可删除边界的期间事实视为阻断项；普通期间、规则和启用期间配置本身不阻断。</p>
 */
@Component
public class AccountingPeriodFinancialFactProbe implements TenantFinancialFactProbe {
    private final AccountingPeriodRepository repository;
    private final AccountingPeriodMapper fixedTables;

    public AccountingPeriodFinancialFactProbe(AccountingPeriodRepository repository) {
        this(repository, null);
    }

    @Autowired
    public AccountingPeriodFinancialFactProbe(AccountingPeriodRepository repository, AccountingPeriodMapper fixedTables) {
        this.repository = repository;
        this.fixedTables = fixedTables;
    }

    @Override
    public String category() {
        return "会计期间";
    }

    @Override
    public boolean hasFinancialFacts(String tenantCode) {
        return repository.findByTenant(tenantCode).stream().anyMatch(period ->
            Set.of("已结转", "已关账", "已结账").contains(period.status())
                || period.carriedRuleCount() > 0
                || period.draftVoucherCount() > 0
        );
    }

    @Override
    public boolean hasFinancialFacts(TenantArchiveTableReadScope scope) {
        if (scope == null || fixedTables == null) {
            throw new TenantLifecycleFenceException("期间财务事实缺少可信固定表读取能力");
        }
        return fixedTables.hasFinancialFacts(scope);
    }
}
