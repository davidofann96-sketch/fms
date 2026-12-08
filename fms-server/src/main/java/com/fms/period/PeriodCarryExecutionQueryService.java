package com.fms.period;

import com.fms.common.exception.BusinessException;
import com.fms.period.PeriodCarryExecutionFactsMapper.ExecutionFact;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 08结果查询的命令账来源。凭证结果由07核对后，再按查看范围及字段资格投影。 */
@Service
class PeriodCarryExecutionQueryService {
    private final TenantTableRouteService routes;
    private final AccountingPeriodMapper periods;
    private final PeriodCarryExecutionFactsMapper executions;

    PeriodCarryExecutionQueryService(TenantTableRouteService routes, AccountingPeriodMapper periods,
                                    PeriodCarryExecutionFactsMapper executions) {
        this.routes = routes;
        this.periods = periods;
        this.executions = executions;
    }

    record Page(String periodId, List<ExecutionFact> facts, Long nextAfterFactId) { }

    /** 只查看本企已登记事实所需的原权限为 period:view，已关闭期间也保留可回查的历史。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Page readPage(String periodId, Long afterFactId) {
        if (periodId == null || periodId.isBlank() || afterFactId != null && afterFactId <= 0
            || !StandardCharsets.UTF_8.newEncoder().canEncode(periodId)) {
            throw new IllegalArgumentException("结转结果查询的会计期间或分页标识无效");
        }
        byte[] periodKey = periodId.getBytes(StandardCharsets.UTF_8);
        if (periodKey.length > 256) throw new IllegalArgumentException("会计期间标识过长");
        String tenant = routes.currentView().getTenantCode();
        try (var scope = routes.currentPeriodBusiness(tenant, PeriodBusinessAction.CARRY_FORWARD_EXECUTION_READ)) {
            var target = periods.findPeriodRow(scope, periodId);
            if (target == null || !periodId.equals(target.getId())) {
                throw new BusinessException(2302, "会计期间不存在", HttpStatus.NOT_FOUND);
            }
            if (target.getYear() < 1 || target.getYear() > 9999 || target.getMonth() < 1 || target.getMonth() > 12) {
                throw unknownPage();
            }
            var facts = executions.readPeriodPage(scope, periodKey, target.getYear(), target.getMonth(), afterFactId);
            // 分页只沿原 fact_id 前进，旧期间字节和待办记录必须保留，缺失结果不影响其出现。
            Long last = afterFactId;
            for (var fact : facts) {
                if (fact.factId() == null || fact.factId() <= 0 || last != null && fact.factId() <= last
                    || !Arrays.equals(periodKey, fact.periodId())
                    || !Integer.valueOf(target.getYear()).equals(fact.periodYear())
                    || !Integer.valueOf(target.getMonth()).equals(fact.periodMonth())) throw unknownPage();
                last = fact.factId();
            }
            scope.checkCurrentAction();
            return new Page(periodId, List.copyOf(facts),
                facts.size() == PeriodCarryExecutionFactsMapper.PAGE_SIZE ? last : null);
        }
    }

    private static TenantLifecycleFenceException unknownPage() {
        return new TenantLifecycleFenceException("无法核实本企业期间的原生结转事实范围");
    }
}
