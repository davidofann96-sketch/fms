package com.fms.businessvoucher;

import com.fms.tenant.TenantFinancialFactProbe;
import org.springframework.stereotype.Component;

/**
 * 业务凭证链接和生成快照财务事实探针。
 *
 * <p>链接和生成快照属于财务事实；模板及变更日志本身不属于财务事实。</p>
 */
@Component
public class BusinessVoucherFinancialFactProbe implements TenantFinancialFactProbe {
    private final BusinessVoucherLinkRepository linkRepository;
    private final BusinessVoucherTemplateRepository templateRepository;

    public BusinessVoucherFinancialFactProbe(
        BusinessVoucherLinkRepository linkRepository,
        BusinessVoucherTemplateRepository templateRepository
    ) {
        this.linkRepository = linkRepository;
        this.templateRepository = templateRepository;
    }

    @Override
    public String category() {
        return "业务凭证";
    }

    @Override
    public boolean hasFinancialFacts(String tenantCode) {
        return linkRepository.existsByTenant(tenantCode)
            || templateRepository.existsSnapshotByTenant(tenantCode);
    }
}
