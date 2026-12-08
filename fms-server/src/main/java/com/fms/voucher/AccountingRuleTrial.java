package com.fms.voucher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fms.common.exception.BusinessException;
import com.fms.voucher.AccountingRuleExpression.Budget;
import com.fms.voucher.AccountingRuleExpression.Compiled;
import com.fms.voucher.AccountingRuleExpression.Grain;
import com.fms.voucher.AccountingRuleExpression.Input;
import com.fms.voucher.AccountingRuleExpression.Schema;
import com.fms.voucher.AccountingRuleExpression.Type;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;

/** 07内部计算。调用方先从确切事件和本企映射解析目标并绑定来源范围。 */
final class AccountingRuleTrial {
    private static final BigDecimal MAX_CARRY_FORWARD_AMOUNT = new BigDecimal("999999999999.999999");
    private AccountingRuleTrial() { }

    enum Side { DEBIT, CREDIT }

    record Entry(String key, Grain grain, Side side, String accountRole, List<String> auxiliaryRoles,
                 Compiled amount, List<Compiled> conditions) {
        boolean matches(Input input, Budget budget) {
            return conditions.stream().allMatch(condition -> condition.condition(input, budget));
        }
    }
    record Plan(LocalDate validFrom, LocalDate validTo, List<Compiled> conditions, Map<String, Entry> entries) { }

    /** 事件条件读取完整事件。各分录上下文只暴露其所绑定的单据、行或明细组。 */
    record Event(LocalDate accountingDate, Input input, Iterable<Target> targets) { }

    /** 科目键在来源版本内解释。平台样例使用公共科目码，企业执行使用已核科目身份。 */
    record Target(String entryKey, Grain grain, String sourceUnitKey, String sourceEvidenceRef,
                  String groupKey, String subjectKey, String currencyCode, BigDecimal originalAmount,
                  Input input, List<AuxiliaryValue> auxiliaryValues) {
        Target {
            auxiliaryValues = List.copyOf(auxiliaryValues);
        }
    }

    /** 用解析时的稳定值键保留完整组合，使结果证据可回查到同一个计算目标。 */
    record AuxiliaryValue(String dimCode, String valueKey) { }

    record Line(Target target, Side side, BigDecimal functionalAmount) { }
    record Group(String key, List<Line> lines, BigDecimal debit, BigDecimal credit) {
        BigDecimal difference() { return debit.subtract(credit); }
    }

    record Calculation(boolean matched, List<Group> groups, boolean allTargetsZero) {
        void requireBalanced() {
            if (!matched) throw invalid("结转试算的会计日期或事件不满足规则条件");
            if (groups.stream().anyMatch(group -> group.difference().signum() != 0)) {
                throw invalid("结转规则试算的凭证分组借贷金额不平，须核对实际差额");
            }
        }
    }

    private record ExecutionKey(String entryKey, String sourceUnitKey) { }

    static Plan compile(LocalDate from, LocalDate to, JsonNode conditions, JsonNode entries, Schema schema) {
        if (!entries.isArray() || entries.isEmpty()) throw invalid("结转规则缺少实际分录");
        var predicates = compileConditions(conditions, Grain.DOCUMENT, schema);
        var compiled = new LinkedHashMap<String, Entry>();
        for (JsonNode entry : entries) {
            String key = entry.path("entryRuleKey").textValue();
            JsonNode order = entry.path("order");
            if (key == null || !key.matches("[0-9a-f]{32}") || compiled.containsKey(key)
                || !order.isIntegralNumber() || !order.canConvertToInt() || order.intValue() != compiled.size() + 1
                || !nonBlank(entry.path("accountRole")) || !entry.path("auxiliaryRoles").isArray()) {
                throw invalid("结转规则分录缺少唯一稳定键、完整顺序或会计角色");
            }
            Grain grain = enumeration(Grain.class, entry.path("grain"));
            Side side = enumeration(Side.class, entry.path("direction"));
            Compiled amount = AccountingRuleExpression.compile(AccountingRuleExpressionDecoder.decode(entry.path("expression")),
                Type.AMOUNT, grain, schema);
            // 条件和金额使用同一粒度，利润与亏损可以按来源行的借贷方向选中各自成对的分录。
            List<Compiled> entryConditions = entry.has("conditions")
                ? compileConditions(entry.path("conditions"), grain, schema) : List.of();
            // 角色属于分录规则的不可变定义，目标解析须使用此版所声明的科目和辅助角色。
            compiled.put(key, new Entry(key, grain, side, entry.path("accountRole").textValue(),
                auxiliaryRoles(entry.path("auxiliaryRoles")), amount, entryConditions));
        }
        return new Plan(from, to, predicates, Collections.unmodifiableMap(compiled));
    }

    private static List<String> auxiliaryRoles(JsonNode values) {
        var roles = new ArrayList<String>();
        var seen = new HashSet<String>();
        for (JsonNode value : values) {
            if (!nonBlank(value) || !seen.add(value.textValue())) {
                throw invalid("结转规则分录的辅助角色须有确切身份且不得重复");
            }
            roles.add(value.textValue());
        }
        return List.copyOf(roles);
    }

    private static List<Compiled> compileConditions(JsonNode conditions, Grain grain, Schema schema) {
        var predicates = new ArrayList<Compiled>();
        if (conditions.isArray()) {
            for (JsonNode condition : conditions) {
                predicates.add(AccountingRuleExpression.compile(AccountingRuleExpressionDecoder.decode(condition),
                    Type.BOOLEAN, grain, schema));
            }
        } else {
            predicates.add(AccountingRuleExpression.compile(AccountingRuleExpressionDecoder.decode(conditions),
                Type.BOOLEAN, grain, schema));
        }
        return List.copyOf(predicates);
    }

    static Calculation calculateCarryForward(Plan plan, Event event) {
        return calculateCarryForward(plan, event, new Budget());
    }

    static Calculation calculateCarryForward(Plan plan, Event event, Budget budget) {
        if (event == null || event.accountingDate() == null || event.input() == null || event.targets() == null) {
            throw invalid("结转试算缺少确切事件输入或会计日期");
        }
        if (event.accountingDate().isBefore(plan.validFrom())
            || plan.validTo() != null && event.accountingDate().isAfter(plan.validTo())
            || plan.conditions().stream().anyMatch(condition -> !condition.condition(event.input(), budget))) {
            return new Calculation(false, List.of(), false);
        }
        var matchingDocuments = new LinkedHashSet<String>();
        for (Entry entry : plan.entries().values()) {
            if (entry.grain() == Grain.DOCUMENT && entry.matches(event.input(), budget)) {
                matchingDocuments.add(entry.key());
            }
        }
        var executions = new HashSet<ExecutionKey>();
        var groups = new LinkedHashMap<String, List<Line>>();
        boolean allTargetsZero = true;
        for (Target target : event.targets()) {
            budget.step();
            if (target == null) throw invalid("结转试算存在缺少来源的目标");
            Entry entry = plan.entries().get(target.entryKey());
            if (entry == null || entry.grain() != target.grain() || target.input() == null) {
                throw invalid("结转试算分录的粒度、来源、目标科目或身份不完整");
            }
            boolean document = entry.grain() == Grain.DOCUMENT;
            // 计算时重核命中范围，使未命中的分录不参与借贷平衡与零影响证明。
            if (document ? !matchingDocuments.contains(entry.key()) : !entry.matches(target.input(), budget)) {
                continue;
            }
            String unit = document ? "" : target.sourceUnitKey();
            if (missing(target.sourceUnitKey()) || missing(target.groupKey()) || missing(target.sourceEvidenceRef())
                || missing(target.subjectKey()) || missing(target.currencyCode()) || target.originalAmount() == null
                || !executions.add(new ExecutionKey(target.entryKey(), unit))) {
                throw invalid("结转试算分录的粒度、来源、目标科目或身份不完整");
            }
            // 08沿已核来源的精确金额，不套17/12两位规则。显式ROUND仍在表达式中执行。
            BigDecimal functional = entry.amount().amount(target.input(), budget).exactDecimal();
            requireCarryForwardCapacity(functional);
            allTargetsZero &= functional.signum() == 0 && target.originalAmount().signum() == 0;
            groups.computeIfAbsent(target.groupKey(), key -> new ArrayList<>()).add(new Line(target, entry.side(), functional));
        }
        // 命中条件的单据级分录对整张事件执行一次。遗漏会同时改变平衡和全零结论。
        for (String key : matchingDocuments) {
            if (!executions.contains(new ExecutionKey(key, ""))) {
                throw invalid("结转试算缺少单据级分录执行结果：" + key);
            }
        }
        if (groups.isEmpty()) throw invalid("结转试算没有可核目标，不能按零影响处理");
        var result = new ArrayList<Group>();
        groups.forEach((groupKey, lines) -> {
            BigDecimal debit = BigDecimal.ZERO;
            BigDecimal credit = BigDecimal.ZERO;
            for (Line line : lines) {
                if (line.side() == Side.DEBIT) debit = debit.add(line.functionalAmount());
                else credit = credit.add(line.functionalAmount());
            }
            result.add(new Group(groupKey, List.copyOf(lines), debit, credit));
        });
        return new Calculation(true, List.copyOf(result), allTargetsZero);
    }

    private static void requireCarryForwardCapacity(BigDecimal amount) {
        if (amount.stripTrailingZeros().scale() > 6 || amount.abs().compareTo(MAX_CARRY_FORWARD_AMOUNT) > 0) {
            throw invalid("结转分录金额无法以凭证六位容量无损保存");
        }
    }

    private static <T extends Enum<T>> T enumeration(Class<T> type, JsonNode value) {
        if (value.isTextual()) {
            try {
                return Enum.valueOf(type, value.textValue());
            } catch (IllegalArgumentException unknown) {
                // 配置只能提交受限目录中的粒度或借贷方向。
            }
        }
        throw invalid("结转规则使用了未登记的分录粒度或借贷方向");
    }

    private static boolean nonBlank(JsonNode value) {
        return value.isTextual() && !value.textValue().isBlank();
    }

    private static boolean missing(String value) {
        return value == null || value.isBlank();
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(2403, message, HttpStatus.BAD_REQUEST);
    }
}
