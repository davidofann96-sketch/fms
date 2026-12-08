package com.fms.voucher;

import com.fms.common.exception.BusinessException;
import com.fms.period.AccountingPeriodMapper;
import com.fms.period.AccountingPeriodRow;
import com.fms.period.PeriodCarryExecutionFactsMapper;
import com.fms.period.PeriodCarryExecutionFactsMapper.ExecutionFact;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessAction;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 在08授权的期间内同时取得06封存期初和07已记账事实。 */
@Service
public class CarryForwardAccountingSource {
    private final TenantTableRouteService routes;
    private final AccountingPeriodMapper periods;
    private final CarryForwardOpeningSource opening;
    private final CarryForwardPostedSource posted;
    private final PeriodCarryRuleVersionMapper rules;
    private final PeriodCarryExecutionFactsMapper executions;
    private final AccountingEventTypeCatalog events;
    private final CarryForwardGenerationReader generations;

    public CarryForwardAccountingSource(TenantTableRouteService routes, AccountingPeriodMapper periods,
        CarryForwardOpeningSource opening, CarryForwardPostedSource posted, PeriodCarryRuleVersionMapper rules,
        PeriodCarryExecutionFactsMapper executions, AccountingEventTypeCatalog events,
        CarryForwardGenerationReader generations) {
        this.routes = routes;
        this.periods = periods;
        this.opening = opening;
        this.posted = posted;
        this.rules = rules;
        this.executions = executions;
        this.events = events;
        this.generations = generations;
    }

    public record Snapshot(String tenantCode, String periodId, LocalDate accountingDate, String subjectVersionCode,
                           CarryForwardOpeningSource.Snapshot opening, CarryForwardPostedSource.Snapshot posted,
                           List<Rule> rules, List<ExecutionFact> executions) { }

    public record Rule(String ruleCode, String name, boolean enabled, boolean systemPreset, String frequency,
                       String direction, String sourceScope, String targetCode, String voucherMode,
                       Long declaredRuleId, Long declaredVersionId, ForwardRuleVersion versionAtAccountingDate) { }

    public record ForwardRuleVersion(long ruleId, long versionId, long versionNo, long eventTypeId, long typeVersionId,
                                     LocalDate validFrom, LocalDate validTo, String definitionJson) { }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CarryForwardBalanceProjection.Observation readBalances(String periodId) {
        return CarryForwardBalanceProjection.from(read(periodId));
    }

    /** 原生操作和07生成修订在同一企业锁内回读，避免把切换中的结果指针和分录拼成一份结果。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CarryForwardGenerationReader.Observation readGeneration(String periodId, long operationId, Long generationId) {
        if (periodId == null || periodId.isBlank() || operationId <= 0 || generationId != null && generationId <= 0) {
            throw unknownExecution();
        }
        var route = routes.currentExclusiveWrite();
        try (var period = routes.currentPeriodBusiness(route, PeriodBusinessAction.CARRY_FORWARD_INPUT)) {
            var target = periods.findPeriodRow(period, periodId);
            if (target == null || !periodId.equals(target.getId()) || naturalMonth(target) == null) throw unknownExecution();

            var operation = executions.findPeriodOperation(period, periodId.getBytes(StandardCharsets.UTF_8), operationId);
            if (operation == null || !Long.valueOf(operationId).equals(operation.factId())
                || !Integer.valueOf(target.getYear()).equals(operation.periodYear())
                || !Integer.valueOf(target.getMonth()).equals(operation.periodMonth())
                || !Arrays.equals(periodId.getBytes(StandardCharsets.UTF_8), operation.periodId())) {
                throw unknownExecution();
            }
            try (var facts = routes.currentPeriodCarryForwardFactRead(period, target.getYear())) {
                var result = generations.read(facts, operation, target.getEndDate(), generationId);
                facts.requireCarryForwardFacts();
                period.checkCurrentAction();
                return result;
            }
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Snapshot read(String periodId) {
        if (periodId == null || periodId.isBlank()) throw unknownPeriod();
        var route = routes.currentExclusiveWrite();
        // 期初封存和凭证记账受同一企业排他锁保护，不能分两次观察后拼接为同一输入。
        try (var period = routes.currentPeriodBusiness(route, PeriodBusinessAction.CARRY_FORWARD_INPUT)) {
            var target = periods.findPeriodRow(period, periodId);
            if (target == null || !periodId.equals(target.getId())) throw unknownPeriod();
            var naturalMonth = requireOpenMonth(target);
            var enabled = periods.findPeriodEnabledRow(period, target.getYear());
            if (enabled == null || enabled.getYear() != target.getYear() || enabled.getPeriodId() == null) {
                throw unknownPeriod();
            }
            var first = periods.findPeriodRow(period, enabled.getPeriodId());
            if (first == null || !enabled.getPeriodId().equals(first.getId()) || first.getYear() != target.getYear()
                || first.getMonth() < 1 || first.getMonth() > target.getMonth()) throw unknownPeriod();
            var ruleFacts = readRules(period, target.getEndDate());
            var executionFacts = readExecutions(period, target);
            try (var facts = routes.currentPeriodCarryForwardFactRead(period, target.getYear())) {
                var originalOpening = opening.read(facts, target.getMonth());
                var originalPosted = posted.read(facts, target.getEndDate());
                var version = facts.getVersionCode();
                if (!period.getTenantCode().equals(originalOpening.tenantCode())
                    || !version.equals(originalOpening.versionCode()) || originalOpening.year() != target.getYear()
                    || originalOpening.periodStart().isAfter(naturalMonth.atDay(1))
                    || originalPosted.year() != target.getYear() || !target.getEndDate().equals(originalPosted.throughDate())) {
                    throw new BusinessException(409104, "结转来源的企业、年度或期间范围不一致", HttpStatus.CONFLICT);
                }
                facts.requireCarryForwardFacts();
                period.checkCurrentAction();
                return new Snapshot(period.getTenantCode(), periodId, target.getEndDate(), version, originalOpening,
                    originalPosted, ruleFacts, executionFacts);
            }
        }
    }

    private List<Rule> readRules(PeriodBusinessScope scope, LocalDate accountingDate) {
        var event = events.requirePeriodForwardVersion();
        return rules.readBoundRules(scope).stream().map(row -> {
            if (row.enabled() == null || row.enabled() < 0 || row.enabled() > 1
                || row.systemPreset() == null || row.systemPreset() < 0 || row.systemPreset() > 1) {
                throw missingRule();
            }
            // 兼容原规则读回，只有确切主档、正版本及真实前向事件一致才作为试算输入。
            ForwardRuleVersion version = null;
            if (row.ruleId() != null && row.ruleId() > 0 && row.versionId() != null && row.versionId() > 0
                && row.versionNo() != null && row.versionNo() > 0 && "ACTIVE".equals(row.status())
                && Long.valueOf(event.eventTypeId()).equals(row.eventTypeId())
                && Long.valueOf(event.typeVersionId()).equals(row.typeVersionId())
                && row.validFrom() != null && !accountingDate.isBefore(row.validFrom())
                && (row.validTo() == null || !accountingDate.isAfter(row.validTo()))
                && row.definitionJson() != null && !row.definitionJson().isBlank()) {
                version = new ForwardRuleVersion(row.ruleId(), row.versionId(), row.versionNo(), row.eventTypeId(),
                    row.typeVersionId(), row.validFrom(), row.validTo(), row.definitionJson());
            }
            String targetCode = row.targetCode() == null ? null : decodeIdentity(row.targetCode());
            return new Rule(decodeIdentity(row.code()), row.name(), row.enabled() == 1, row.systemPreset() == 1,
                row.frequency(), row.direction(), row.sourceScope(), targetCode, row.voucherMode(), row.declaredRuleId(),
                row.declaredVersionId(), version);
        }).toList();
    }

    private List<ExecutionFact> readExecutions(PeriodBusinessScope scope, AccountingPeriodRow target) {
        var periodMonths = new HashMap<String, Integer>();
        for (var period : periods.findPeriodRowsByYear(scope, target.getYear())) {
            if (period.getId() == null || period.getYear() != target.getYear()
                || periodMonths.putIfAbsent(period.getId(), period.getMonth()) != null) throw unknownPeriod();
        }
        var result = new ArrayList<ExecutionFact>();
        Long after = null;
        for (;;) {
            var page = executions.readPage(scope, target.getYear(), target.getMonth(), after);
            for (var fact : page) {
                String boundPeriod = decodeIdentity(fact.periodId());
                if (!Integer.valueOf(target.getYear()).equals(fact.periodYear()) || fact.periodMonth() == null
                    || !fact.periodMonth().equals(periodMonths.get(boundPeriod)) || fact.periodMonth() > target.getMonth()
                    || fact.factId() == null || fact.factId() <= 0 || after != null && fact.factId() <= after) {
                    throw new BusinessException(409104, "结转命令与实际期间或阶段顺序不一致", HttpStatus.CONFLICT);
                }
                result.add(fact);
                after = fact.factId();
            }
            if (page.size() < PeriodCarryExecutionFactsMapper.PAGE_SIZE) return List.copyOf(result);
        }
    }

    private static String decodeIdentity(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > 256) throw missingRule();
        String code = new String(bytes, StandardCharsets.UTF_8);
        if (!Arrays.equals(bytes, code.getBytes(StandardCharsets.UTF_8))) throw missingRule();
        return code;
    }

    private static BusinessException missingRule() {
        return new BusinessException(409104, "本企业结转规则或阶段记录的原始身份无法核实", HttpStatus.CONFLICT);
    }

    private static YearMonth requireOpenMonth(AccountingPeriodRow target) {
        var month = naturalMonth(target);
        if (!"进行中".equals(target.getStatus()) || month == null) throw unknownPeriod();
        return month;
    }

    private static YearMonth naturalMonth(AccountingPeriodRow target) {
        if (target.getYear() < 1000 || target.getYear() > 9999 || target.getMonth() < 1 || target.getMonth() > 12) {
            return null;
        }
        var month = YearMonth.of(target.getYear(), target.getMonth());
        return month.atDay(1).equals(target.getStartDate()) && month.atEndOfMonth().equals(target.getEndDate())
            ? month : null;
    }

    private static BusinessException unknownExecution() {
        return new BusinessException(409104, "无法核实本企业原生结转操作及其实际期间", HttpStatus.CONFLICT);
    }

    private static BusinessException unknownPeriod() {
        return new BusinessException(409104, "期末结转须使用本企业已启用且进行中的真实期间", HttpStatus.CONFLICT);
    }
}
