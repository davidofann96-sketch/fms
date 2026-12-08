package com.fms.report;

import com.fms.tenant.TenantFinancialFactProbe;
import com.fms.tenant.TenantTableRouteService.TenantArchiveTableReadScope;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 正式报表快照和现金流手工项财务事实探针。
 *
 * <p>正式报表快照和现金流手工项属于财务事实；模板配置和试算投影不由本探针阻断。</p>
 */
@Component
public class ReportFinancialFactProbe implements TenantFinancialFactProbe {
    private final FinancialReportSnapshotRepository snapshotRepository;
    private final CashFlowManualItemRepository cashFlowManualItemRepository;
    private final ReportArchiveFinancialFactMapper fixedTables;

    @Autowired
    public ReportFinancialFactProbe(ReportArchiveFinancialFactMapper fixedTables) {
        this(null, null, fixedTables);
    }

    ReportFinancialFactProbe(
        FinancialReportSnapshotRepository snapshotRepository,
        CashFlowManualItemRepository cashFlowManualItemRepository
    ) {
        this(snapshotRepository, cashFlowManualItemRepository, null);
    }

    private ReportFinancialFactProbe(
        FinancialReportSnapshotRepository snapshotRepository,
        CashFlowManualItemRepository cashFlowManualItemRepository,
        ReportArchiveFinancialFactMapper fixedTables
    ) {
        this.snapshotRepository = snapshotRepository;
        this.cashFlowManualItemRepository = cashFlowManualItemRepository;
        this.fixedTables = fixedTables;
    }

    @Override
    public String category() {
        return "正式报表";
    }

    @Override
    public boolean hasFinancialFacts(String tenantCode) {
        return snapshotRepository.existsByTenant(tenantCode)
            || cashFlowManualItemRepository.existsByTenant(tenantCode);
    }

    @Override
    public boolean hasFinancialFacts(TenantArchiveTableReadScope scope) {
        if (scope == null || fixedTables == null) {
            throw new IllegalStateException("正式报表财务事实读取未接入可信企业固定表");
        }
        return fixedTables.hasFacts(scope);
    }
}
