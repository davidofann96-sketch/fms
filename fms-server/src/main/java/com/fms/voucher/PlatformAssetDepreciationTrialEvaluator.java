package com.fms.voucher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.common.exception.BusinessException;
import com.fms.subject.AccountingSubjectService.PlatformTrialSubjectSource;
import com.fms.voucher.AccountingRuleExpression.Budget;
import com.fms.voucher.AccountingRuleExpression.Field;
import com.fms.voucher.AccountingRuleExpression.Grain;
import com.fms.voucher.AccountingRuleExpression.Input;
import com.fms.voucher.AccountingRuleExpression.Scope;
import com.fms.voucher.AccountingRulePresetSources.Resolved;
import com.fms.voucher.AccountingRuleTrial.AuxiliaryValue;
import com.fms.voucher.AccountingRuleTrial.Entry;
import com.fms.voucher.AccountingRuleTrial.Event;
import com.fms.voucher.AccountingRuleTrial.Line;
import com.fms.voucher.AccountingRuleTrial.Side;
import com.fms.voucher.AccountingRuleTrial.Target;
import com.fms.voucher.PlatformAccountingMappingDefinition.AuxiliaryTarget;
import com.fms.voucher.PlatformAccountingMappingDefinition.Mapping;
import com.fms.voucher.PlatformAccountingMappingDefinition.SubjectTarget;
import com.fms.voucher.PlatformAssetPostingTrialSamples.Sample;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;

/** 以隔离登记的折旧原事实验证平台规则，正式制证仍须取得真实企业的已确认批次。 */
final class PlatformAssetDepreciationTrialEvaluator {
    static final String EXPENSE_SCOPE = "ASSET_DEPRECIATION_EXPENSE";
    static final String ACCUMULATED_SCOPE = "ASSET_DEPRECIATION_ACCUMULATED";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String CURRENCY = "CNY";

    private PlatformAssetDepreciationTrialEvaluator() { }

    static ObjectNode evaluate(Sample sample, JsonNode registration, Resolved plan, List<Mapping> mappings,
        PlatformTrialSubjectSource subjects, Set<String> dimensionCodes, JsonNode grouping) {
        var facts = sample.facts();
        var header = facts.path("header");
        var details = facts.path("sourceDetails");
        LocalDate date = date(header, "accountingDate");
        String batch = id(header, "batchId");
        id(header, "sourceVersion");
        String evidence = "TRIAL-" + sample.code();
        if (!evidence.equals(text(header, "sourceEvidenceRef")) || !bool(header, "eligibleAssetCoverageComplete")
            || bool(header, "priorEffectiveImpactPending") || !details.isArray() || details.isEmpty()
            || integer(header, "eligibleAssetCount") != details.size()
            || !text(registration, "code").equals(text(facts, "registrationCode"))
            || !date.equals(date(registration, "accountingDate")) || date.getMonthValue() != integer(facts, "month")
            || date.getYear() != subjects.version().year()
            || integer(registration, "subjectYear") != subjects.version().year()
            || !text(registration, "subjectVersionCode").equals(subjects.version().versionCode())) {
            throw invalid("折旧批次范围、前序影响或所锁科目版无法核实");
        }
        var fieldCodes = groupingFields(grouping);
        var positive = new ArrayList<Row>();
        var zero = new ArrayList<String>();
        var keys = new HashSet<String>();
        var assets = new HashSet<String>();
        var usedSubjectIds = new HashMap<String, String>();
        String rejection = null;
        for (JsonNode detail : details) {
            String key = text(detail, "sourceLineKey");
            int lineNo = integer(detail, "lineNo");
            if (lineNo < 1 || !batch.equals(id(detail, "batchId")) || !key.equals(batch + "/" + lineNo)
                || !keys.add(key) || !assets.add(id(detail, "assetId"))
                || !text(detail, "calculationProofRef").equals(evidence + "-" + lineNo)
                || integer(detail, "calculationRuleVersionNo") < 1) throw invalid("缺少唯一的折旧原行及计算依据");
            id(detail, "assetFactVersion");
            String accumulated = text(detail, "categoryAccumulatedSubjectCode");
            if (!accumulated.equals(text(registration, "categoryAccumulatedSubjectCode"))) {
                throw invalid("累计折旧科目与原分类不一致");
            }
            requireSubject(subjects, registration, accumulated, true, usedSubjectIds);
            var amount = calculateAmount(detail.path("calculation"), date);
            var expense = resolveExpense(detail.path("expenseResolution"), registration);
            if (amount == null || expense.rejection() != null) {
                String reason = amount == null ? "MISSING_WORKLOAD" : expense.rejection();
                if (rejection != null && !rejection.equals(reason)) throw invalid("样例包含多个未单独登记的拒绝原因");
                rejection = reason;
                continue;
            }
            requireSubject(subjects, registration, expense.subjectCode(), false, usedSubjectIds);
            if (amount.signum() == 0) {
                zero.add(key);
            } else {
                positive.add(new Row(key, text(detail, "categoryCode"), expense.subjectCode(),
                    accumulated, amount, detail));
            }
        }
        if (rejection != null) return verify(sample, outcome(List.of(), List.of(), 0, List.of(), rejection));
        if (positive.isEmpty()) return verify(sample, outcome(List.of(), zero, 0, List.of(), null));
        var budget = new Budget();
        var targets = new ArrayList<Target>();
        var lineFields = positive.stream().map(Row::fields).toList();
        for (Row row : positive) {
            var input = new SampleInput(date, row.fields(), fieldCodes, lineFields);
            var sides = EnumSet.noneOf(Side.class);
            for (Entry entry : plan.plan().entries().values()) {
                if (entry.grain() != Grain.LINE) throw invalid("正常折旧分录须绑定实际原行");
                if (!entry.matches(input, budget)) continue;
                if (!sides.add(entry.side())) throw invalid("同一原行的借方或贷方重复命中");
                var subject = PlatformAssetPostingTrialEvaluator.select(mappings, SubjectTarget.class,
                    entry.accountRole(), entry, plan, input, budget, registration);
                boolean debit = entry.side() == Side.DEBIT;
                String scope = debit ? EXPENSE_SCOPE : ACCUMULATED_SCOPE;
                if (!scope.equals(subject.sourceScopeKind()) || !"EVENT_SOURCE_SUBJECT".equals(subject.mode())
                    || subject.subjectCode() != null || subject.sourceScopeSubjectCode() != null
                    || subject.subjectYear() != subjects.version().year()
                    || !subject.subjectVersionCode().equals(subjects.version().versionCode())) {
                    throw invalid("折旧科目角色、方向或公共版与本方原事实不一致");
                }
                var auxiliary = auxiliaryValues(entry, row.facts(), debit ? "expense" : "accumulated", evidence,
                    registration, plan, mappings, input, budget, dimensionCodes);
                targets.add(new Target(entry.key(), entry.grain(), row.key(), sample.sha256(), groupKey(row, fieldCodes),
                    debit ? row.expense() : row.accumulated(), CURRENCY, row.amount(), input, auxiliary));
            }
            if (!sides.equals(EnumSet.allOf(Side.class))) throw invalid("非零折旧原行缺少完整的一借一贷");
        }
        var result = AccountingRuleTrial.calculateCarryForward(plan.plan(),
            new Event(date, new SampleInput(date, Map.of(), List.of(), lineFields), targets), budget);
        result.requireBalanced();
        var lines = result.groups().stream().flatMap(group -> group.lines().stream()).sorted(
            Comparator.comparing((Line line) -> line.target().sourceUnitKey())
                .thenComparing(line -> line.target().subjectKey()).thenComparing(line -> line.side().name()))
            .map(line -> voucherLine(line, registration)).toList();
        return verify(sample, outcome(positive.stream().map(Row::key).toList(), zero, result.groups().size(), lines, null));
    }

    private static BigDecimal calculateAmount(JsonNode detail, LocalDate date) {
        if (date(detail, "eligibleFrom").isAfter(date)) throw invalid("折旧明细尚未达到计提日期");
        BigDecimal cost = amount(detail, "capitalizationValue");
        BigDecimal residual = amount(detail, "residualValue");
        BigDecimal before = amount(detail, "accumulatedBefore");
        BigDecimal depreciable = cost.subtract(residual);
        BigDecimal remaining = depreciable.subtract(before);
        if (remaining.signum() < 0) throw invalid("累计折旧超出原可折旧额");
        if (detail.has("residualRatePercent")) {
            var rate = decimal(detail, "residualRatePercent", false);
            if (rate.compareTo(BigDecimal.valueOf(100)) > 0
                || cost.multiply(rate).movePointLeft(2).setScale(6, RoundingMode.HALF_UP).compareTo(residual) != 0) {
                throw invalid("登记残值不等于合法原额与残值率");
            }
        }
        BigDecimal calculated;
        switch (text(detail, "method")) {
            case "平均年限法" -> {
                int useful = integer(detail, "usefulMonths");
                int months = integer(detail, "monthsBefore");
                if (useful < 1 || months < 1 || months > useful || integer(detail, "monthsAfter") != months - 1) {
                    throw invalid("折旧使用月数或终期依据无法核实");
                }
                calculated = months == 1 ? remaining
                    : nonTerminal(depreciable.divide(BigDecimal.valueOf(useful), 2, RoundingMode.HALF_UP), remaining);
            }
            case "工作量法" -> {
                BigDecimal total = decimal(detail, "totalWorkload", false);
                BigDecimal previous = decimal(detail, "workloadBefore", false);
                if (total.signum() <= 0 || previous.compareTo(total) > 0) throw invalid("原累计工作量不合法");
                if (!bool(detail, "workloadConfirmed") && detail.path("currentWorkload").isNull()
                    && detail.path("currentDepreciation").isNull() && detail.path("accumulatedAfter").isNull()
                    && detail.path("netValueAfter").isNull()) return null;
                if (!bool(detail, "workloadConfirmed")) throw invalid("工作量缺确认却存在计算结果");
                BigDecimal current = decimal(detail, "currentWorkload", false);
                int comparison = previous.add(current).compareTo(total);
                if (comparison > 0) throw invalid("当期工作量超出原剩余工作量");
                calculated = comparison == 0 ? remaining
                    : nonTerminal(depreciable.multiply(current).divide(total, 2, RoundingMode.HALF_UP), remaining);
            }
            default -> throw invalid("样例未登记该折旧计算方法");
        }
        // A2终期继承剩余原额，非终期上限向下取分，显示金额不能改写事实。
        if (calculated.compareTo(amount(detail, "currentDepreciation")) != 0
            || before.add(calculated).compareTo(amount(detail, "accumulatedAfter")) != 0
            || cost.subtract(before.add(calculated)).compareTo(amount(detail, "netValueAfter")) != 0) {
            throw invalid("本期折旧、累计或净值不能从原依据复算");
        }
        return calculated.setScale(6, RoundingMode.UNNECESSARY);
    }

    private static BigDecimal nonTerminal(BigDecimal rounded, BigDecimal remaining) {
        return rounded.min(remaining.setScale(2, RoundingMode.DOWN));
    }

    private static Expense resolveExpense(JsonNode facts, JsonNode registration) {
        id(facts, "feeRuleVersionId");
        boolean direct = bool(facts, "departmentRuleMatched");
        boolean organization = bool(facts, "organizationMappingRequired");
        boolean matched = bool(facts, "organizationRuleMatched");
        String status = text(facts, "mappingStatus");
        boolean valid = switch (status) {
            case "DIRECT" -> direct && !organization && !matched;
            case "PROVEN_NO_DIMENSION" -> !direct && !organization && !matched;
            case "UNIQUE_VALID_MATCH" -> !direct && organization && matched;
            case "UNIQUE_VALID_NO_MATCH", "MISSING", "INACTIVE", "AMBIGUOUS" -> !direct && organization && !matched;
            default -> false;
        };
        if (!valid) throw invalid("费用规则匹配与组织映射依据矛盾");
        if (Set.of("MISSING", "INACTIVE", "AMBIGUOUS").contains(status)) {
            if (!facts.path("resolvedExpenseSubjectCode").isNull()) throw invalid("组织映射未通过却解析出费用科目");
            return new Expense(null, "ORGANIZATION_MAPPING_" + status);
        }
        String code = text(registration, direct || matched ? "configuredDepartmentExpenseSubjectCode" : "defaultExpenseSubjectCode");
        if (!code.equals(text(facts, "resolvedExpenseSubjectCode"))) throw invalid("费用科目与本方规则复算不符");
        return new Expense(code, null);
    }

    private static void requireSubject(PlatformTrialSubjectSource subjects, JsonNode registration, String code,
        boolean accumulated, Map<String, String> usedSubjectIds) {
        var matches = subjects.subjects().stream().filter(subject -> code.equals(subject.subjectCode())).toList();
        var binding = registration.path("isolatedSubjectBindings").path(code);
        String stableId = id(binding, "stableSubjectId");
        String prior = usedSubjectIds.putIfAbsent(stableId, code);
        if (matches.size() != 1 || !subjects.version().versionCode().equals(text(binding, "subjectVersionCode"))
            || prior != null && !prior.equals(code)
            || accumulated && !("资产".equals(matches.getFirst().category()) && "贷".equals(matches.getFirst().direction()))
            || !accumulated && !"借".equals(matches.getFirst().direction())) {
            throw invalid("原科目在锁定的04公共版无唯一合格末级身份");
        }
    }

    private static List<AuxiliaryValue> auxiliaryValues(Entry entry, JsonNode facts, String side, String evidence,
        JsonNode registration, Resolved plan, List<Mapping> mappings, Input input, Budget budget, Set<String> types) {
        var requirements = facts.path("auxiliaryRequirements");
        var original = facts.path("sourceCombinations").path(side);
        if (!requirements.path(side).isArray() || !original.isObject()
            || !(evidence + "-" + side.toUpperCase(java.util.Locale.ROOT) + "-AUX")
                .equals(text(requirements, side + "ProofRef"))) throw invalid("缺少本方05规则与原组合证明");
        var required = new HashSet<String>();
        for (JsonNode dimension : requirements.path(side)) {
            if (!types.contains(dimension.asText()) || !required.add(dimension.asText())) throw invalid("本方必填辅助类型无效");
        }
        var mapped = new HashSet<String>();
        var values = new ArrayList<AuxiliaryValue>();
        for (String role : entry.auxiliaryRoles()) {
            var target = PlatformAssetPostingTrialEvaluator.select(mappings, AuxiliaryTarget.class, role, entry,
                plan, input, budget, registration);
            String code = target.dimensionCode();
            if (!types.contains(code) || !code.equals(target.sourceDimensionCode()) || !mapped.add(code)) {
                throw invalid("辅助角色重复或改变本方原组合的维度身份");
            }
            if (!original.has(code)) continue;
            var value = original.path(code);
            if (!value.equals(registration.path("auxiliaryValues").path(code))) throw invalid("本方原辅助值缺登记依据");
            values.add(new AuxiliaryValue(code, id(value, "valueId")));
        }
        Set<String> present = new HashSet<>();
        for (AuxiliaryValue value : values) present.add(value.dimCode());
        if (!present.containsAll(required) || present.size() != original.size()) throw invalid("本方必填或已选辅助组合不完整");
        return values;
    }

    private static List<String> groupingFields(JsonNode grouping) {
        if (grouping.isObject() && grouping.isEmpty()) return List.of();
        if (!grouping.isObject() || grouping.size() != 1 || !grouping.path("fieldCodes").isArray()) {
            throw invalid("折旧凭证分组声明无效");
        }
        var codes = new ArrayList<String>();
        grouping.path("fieldCodes").forEach(field -> codes.add(field.textValue()));
        return List.copyOf(codes);
    }

    private static String groupKey(Row row, List<String> fields) {
        if (fields.isEmpty()) return row.key();
        var group = JSON.createObjectNode();
        for (String code : fields) group.put(code, row.fields().get(code).toString());
        return AccountingRulePresetSources.trialDefinitionDigest(group);
    }

    private static ObjectNode voucherLine(Line line, JsonNode registration) {
        var target = line.target();
        if (line.functionalAmount().compareTo(target.originalAmount()) != 0) throw invalid("分录金额改变该行折旧原额");
        var result = JSON.createObjectNode().put("sourceLineKey", target.sourceUnitKey()).put("subjectCode", target.subjectKey())
            .put("direction", line.side().name()).put("originalAmount", target.originalAmount().toPlainString())
            .put("functionalAmount", line.functionalAmount().setScale(6, RoundingMode.UNNECESSARY).toPlainString());
        var auxiliary = result.putObject("auxiliaryValues");
        for (AuxiliaryValue value : target.auxiliaryValues()) {
            auxiliary.set(value.dimCode(), registration.path("auxiliaryValues").path(value.dimCode()));
        }
        return result;
    }

    private static ObjectNode outcome(List<String> positive, List<String> zero, int groups, List<ObjectNode> lines, String reason) {
        var result = JSON.createObjectNode().put("voucherGroupCount", groups).put("obligationExists", true)
            .put("requiresAccountingEvent", !positive.isEmpty()).put("batchZeroImpactProofRequired", reason == null && positive.isEmpty());
        var eventRows = result.putArray("eventSourceLineKeys");
        positive.forEach(eventRows::add);
        var zeroRows = result.putArray("zeroProofLineKeys");
        zero.forEach(zeroRows::add);
        var vouchers = result.putArray("voucherLines");
        lines.forEach(vouchers::add);
        if (reason != null) result.put("reason", reason);
        return result;
    }

    private static ObjectNode verify(Sample sample, ObjectNode computed) {
        String state = computed.has("reason") ? "REJECTED" : computed.path("requiresAccountingEvent").booleanValue()
            ? "BALANCED" : "ZERO_EFFECT";
        if (!state.equals(sample.facts().path("result").textValue()) || !computed.equals(sample.facts().path("expected"))) {
            throw invalid("实际结果与登记预期不符：" + sample.code());
        }
        return computed.put("state", state);
    }

    private static int integer(JsonNode flags, String key) {
        var value = flags.path(key);
        if (!value.isIntegralNumber() || !value.canConvertToInt()) throw invalid("折旧事实缺少有效整数 " + key);
        return value.intValue();
    }

    private static LocalDate date(JsonNode facts, String key) {
        try {
            return LocalDate.parse(text(facts, key));
        } catch (DateTimeParseException invalidDate) {
            throw invalid("折旧日期不合法：" + key);
        }
    }

    private static BigDecimal amount(JsonNode facts, String key) { return decimal(facts, key, true); }

    private static BigDecimal decimal(JsonNode facts, String key, boolean monetary) {
        String value = text(facts, key);
        String pattern = monetary ? "[0-9]{1,12}\\.[0-9]{6}" : "[0-9]{1,18}(?:\\.[0-9]{1,6})?";
        if (!value.matches(pattern)) throw invalid("折旧明细金额或工作量无效：" + key);
        return new BigDecimal(value);
    }

    private static String id(JsonNode facts, String key) {
        String value = text(facts, key);
        if (!value.matches("[1-9][0-9]{0,18}")) throw invalid("折旧原身份无效：" + key);
        return value;
    }

    private static String text(JsonNode facts, String key) {
        var value = facts.path(key).textValue();
        if (value == null || value.isBlank()) throw invalid("缺少折旧原事实 " + key);
        return value;
    }

    private static boolean bool(JsonNode facts, String key) {
        var value = facts.path(key);
        if (!value.isBoolean()) throw invalid("折旧资格未明确：" + key);
        return value.booleanValue();
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(4002, "平台正常折旧规则试算失败：" + message, HttpStatus.BAD_REQUEST);
    }

    private record Row(String key, String category, String expense, String accumulated, BigDecimal amount, JsonNode facts) {
        Map<String, Object> fields() {
            return Map.of("categoryCode", category, "categoryAccumulatedSubjectCode", accumulated, "currentDepreciation", amount);
        }
    }

    private record Expense(String subjectCode, String rejection) { }

    private record SampleInput(LocalDate date, Map<String, Object> line, List<String> fields,
                               List<Map<String, Object>> sourceLines) implements Input {
        @Override public Object field(Field field) {
            return switch (field.scope()) {
                case HEADER -> switch (field.code()) {
                    case "currencyCode" -> CURRENCY;
                    case "accountingDate" -> date;
                    default -> null;
                };
                case LINE -> line.get(field.code());
                case GROUP -> fields.contains(field.code()) ? line.get(field.code()) : null;
            };
        }

        @Override public Iterable<?> collectionField(String collection, String code) {
            return "lines".equals(collection) ? sourceLines.stream().map(values -> values.get(code)).toList() : null;
        }
    }
}
