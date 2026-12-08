package com.fms.fund;

import com.fms.tenant.TenantFinancialFactProbe;
import com.fms.tenant.TenantTableRouteService.TenantArchiveTableReadScope;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 资金模块的财务事实探针。
 *
 * <p>只把已经形成资金业务事实的流水、对账或已产出会计结果的自动制证任务纳入
 * 删除门禁。账户、结算方式和规则属于配置。</p>
 */
@Component
public class FundFinancialFactProbe implements TenantFinancialFactProbe {
    private final FundRepository fundRepository;
    private final BankReconciliationRepository reconciliationRepository;
    private final FundVoucherRuleRepository voucherRuleRepository;
    private final FundArchiveFinancialFactMapper fixedTables;

    public FundFinancialFactProbe() {
        this(null, null, null, null);
    }

    @Autowired
    public FundFinancialFactProbe(FundArchiveFinancialFactMapper fixedTables) {
        this(null, null, null, fixedTables);
    }

    FundFinancialFactProbe(
        FundRepository fundRepository,
        BankReconciliationRepository reconciliationRepository,
        FundVoucherRuleRepository voucherRuleRepository
    ) {
        this(fundRepository, reconciliationRepository, voucherRuleRepository, null);
    }

    private FundFinancialFactProbe(
        FundRepository fundRepository,
        BankReconciliationRepository reconciliationRepository,
        FundVoucherRuleRepository voucherRuleRepository,
        FundArchiveFinancialFactMapper fixedTables
    ) {
        this.fundRepository = fundRepository;
        this.reconciliationRepository = reconciliationRepository;
        this.voucherRuleRepository = voucherRuleRepository;
        this.fixedTables = fixedTables;
    }

    @Override
    public String category() {
        return "资金流水";
    }

    @Override
    public boolean hasFinancialFacts(String tenantCode) {
        if (fundRepository == null || reconciliationRepository == null || voucherRuleRepository == null) {
            throw new IllegalStateException("资金财务事实读取未接入可信企业固定表");
        }
        if (fundRepository.findTransactions(tenantCode).stream()
            .anyMatch(transaction -> transaction != null
                && sameTenant(tenantCode, transaction.tenantCode()))) {
            return true;
        }
        if (reconciliationRepository.findByTenant(tenantCode).stream()
            .anyMatch(reconciliation -> reconciliation != null
                && sameTenant(tenantCode, reconciliation.tenantCode()))) {
            return true;
        }
        return voucherRuleRepository.findTasks(tenantCode).stream()
            .anyMatch(task -> task != null
                && sameTenant(tenantCode, task.tenantCode())
                && (task.successCount() > 0 || task.items() != null && task.items().stream()
                    .anyMatch(item -> item != null && positive(item.voucherId()))));
    }

    @Override
    public boolean hasFinancialFacts(TenantArchiveTableReadScope scope) {
        if (scope == null || fixedTables == null) {
            throw new IllegalStateException("资金财务事实读取未接入可信企业固定表");
        }
        return fixedTables.hasFacts(scope);
    }

    private boolean sameTenant(String expected, String actual) {
        return Objects.equals(expected, actual);
    }

    private boolean positive(Long value) {
        return value != null && value > 0;
    }
}
