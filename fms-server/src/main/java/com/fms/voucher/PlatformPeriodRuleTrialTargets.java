package com.fms.voucher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.auxiliary.AuxiliaryPresetVersionService.Item;
import com.fms.subject.AccountingSubjectService.PlatformTrialSubject;
import com.fms.subject.AccountingSubjectService.PlatformTrialSubjectSource;
import com.fms.voucher.AccountingRuleExpression.Budget;
import com.fms.voucher.AccountingRuleExpression.Field;
import com.fms.voucher.AccountingRuleExpression.Input;
import com.fms.voucher.AccountingRuleExpression.Scope;
import com.fms.voucher.AccountingRuleExpression.Type;
import com.fms.voucher.AccountingRulePeriodPresetService.CatalogSelection;
import com.fms.voucher.AccountingRulePeriodPresetService.TrialCase;
import com.fms.voucher.AccountingRulePeriodPresetService.TrialTargets;
import com.fms.voucher.AccountingRulePresetSources.Resolved;
import com.fms.voucher.AccountingRuleTrial.AuxiliaryValue;
import com.fms.voucher.AccountingRuleTrial.Entry;
import com.fms.voucher.AccountingRuleTrial.Event;
import com.fms.voucher.AccountingRuleTrial.Target;
import com.fms.voucher.PlatformAccountingMappingDefinition.AuxiliaryTarget;
import com.fms.voucher.PlatformAccountingMappingDefinition.Mapping;
import com.fms.voucher.PlatformAccountingMappingDefinition.SubjectTarget;
import com.fms.voucher.PlatformRuleTrialSamples.Sample;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 按同版实际映射解析登记样例，范围限已批准的08前向平台试算。 */
@Component
class PlatformPeriodRuleTrialTargets implements TrialTargets {
    private static final String SOURCE = "CARRY_SOURCE";
    private static final String COUNTERPART = "CARRY_COUNTERPART";
    private static final ObjectMapper JSON = new ObjectMapper();
    private final PlatformAccountingMappingDefinition definitions;

    PlatformPeriodRuleTrialTargets(PlatformAccountingMappingDefinition definitions) {
        this.definitions = definitions;
    }

    @Override
    public CatalogSelection selectCatalogs(JsonNode definition, Resolved plan) {
        Integer subjectYear = null;
        String subjectVersion = null;
        String auxiliaryVersion = null;
        var dimensions = new HashSet<String>();
        var roles = new HashSet<String>();
        for (Mapping mapping : parsedMappings(plan)) {
            switch (mapping.target()) {
                case SubjectTarget target -> {
                    // 同次试算的原科目和对方科目须可在同一准则、年度和确切目录还原。
                    if (subjectYear != null && (subjectYear != target.subjectYear()
                        || !subjectVersion.equals(target.subjectVersionCode()))) {
                        throw invalid("来源和对方科目的公共年度或版本不一致");
                    }
                    subjectYear = target.subjectYear();
                    subjectVersion = target.subjectVersionCode();
                    roles.add(mapping.roleKey());
                }
                case AuxiliaryTarget target -> {
                    if (auxiliaryVersion != null && !auxiliaryVersion.equals(target.auxiliaryVersionNo())) {
                        throw invalid("同次试算引用多个不同的公共辅助维度版本");
                    }
                    auxiliaryVersion = target.auxiliaryVersionNo();
                    dimensions.add(target.dimensionCode());
                    dimensions.add(target.sourceDimensionCode());
                }
            }
        }
        if (subjectYear == null || !roles.equals(Set.of(SOURCE, COUNTERPART))) {
            throw invalid("须同时具备本次结转的来源和对方科目映射");
        }
        return new CatalogSelection(subjectYear, subjectVersion, auxiliaryVersion, Set.copyOf(dimensions));
    }

    @Override
    public TrialCase resolve(Sample sample, Resolved plan, PlatformTrialSubjectSource subjects, List<Item> dimensions,
                             Budget budget) {
        var source = subject(subjects, sample.sourceSubjectCode());
        LocalDate date = YearMonth.of(subjects.version().year(), sample.month()).atEndOfMonth();
        var input = sampleInput(sample, plan, subjects, date);
        var mappings = parsedMappings(plan);
        var targets = new ArrayList<Target>();
        String groupKey = groupKey(sample, input);
        for (var entry : plan.plan().entries().values()) {
            if (!entry.matches(input, budget)) continue;
            var mapping = select(mappings, SubjectTarget.class, entry.accountRole(), entry, plan, input, budget);
            var target = resolveSubject(sample, source, subjects, entry.accountRole(), mapping);
            var auxiliary = resolveAuxiliary(sample, entry, plan, mappings, input, dimensions, budget);
            // 原币额来自同一冻结样例。借贷和本位币均由规则正文计算，映射只解析目标身份。
            targets.add(new Target(entry.key(), entry.grain(), sample.code(), sample.sha256(), groupKey,
                target.subjectCode(), sample.currencyCode(), sample.amount(), input, auxiliary));
        }
        return new TrialCase(source.subjectCode(), new Event(date, input, List.copyOf(targets)));
    }

    private List<Mapping> parsedMappings(Resolved plan) {
        return plan.mappings().stream().map(source -> definitions.parse(source.recordType(), source.definition())).toList();
    }

    private static <T> T select(List<Mapping> mappings, Class<T> type, String role, Entry entry, Resolved plan,
                                Input input, Budget budget) {
        T found = null;
        for (var mapping : mappings) {
            if (!role.equals(mapping.roleKey()) || !type.isInstance(mapping.target())) continue;
            var condition = AccountingRuleExpression.compile(AccountingRuleExpressionDecoder.decode(mapping.conditions()),
                Type.BOOLEAN, entry.grain(), plan.schema());
            if (!condition.condition(input, budget)) continue;
            // 同角色的多个映射可分条件配置，但同一个冻结输入只能解析一个目标。
            if (found != null) throw invalid("结转角色匹配到多个映射：" + role);
            found = type.cast(mapping.target());
        }
        if (found == null) throw invalid("结转角色缺少可用映射：" + role);
        return found;
    }

    private static PlatformTrialSubject resolveSubject(Sample sample, PlatformTrialSubject source,
        PlatformTrialSubjectSource subjects, String role, SubjectTarget mapping) {
        if (SOURCE.equals(role) && "EVENT_SOURCE_SUBJECT".equals(mapping.mode())) {
            if (sample.distributionCode() == null) {
                String normalSide = sample.sourceDirection() == AccountingRuleTrial.Side.CREDIT ? "贷" : "借";
                if ("PROFIT_LOSS_CATEGORY".equals(mapping.sourceScopeKind()) && "损益".equals(source.category())
                    && normalSide.equals(source.direction())) return source;
            } else if ("EXACT_SUBJECT".equals(mapping.sourceScopeKind()) && sample.profitCode().equals(source.subjectCode())
                && source.subjectCode().equals(mapping.sourceScopeSubjectCode())) return source;
        }
        if (COUNTERPART.equals(role) && "FIXED_SUBJECT".equals(mapping.mode())) {
            String expected = sample.distributionCode() == null ? sample.profitCode() : sample.distributionCode();
            if (expected.equals(mapping.subjectCode()) && !expected.equals(source.subjectCode())
                && (sample.distributionRoot() == null || PlatformAccountingMappingDefinition.isInDistributionTree(
                    sample.distributionRoot(), expected, subjects.parentBySubjectCode()::get))) {
                return subject(subjects, expected);
            }
        }
        throw invalid("映射的科目模式或来源范围与试算结转用途不一致：" + role);
    }

    private static List<AuxiliaryValue> resolveAuxiliary(Sample sample, Entry entry, Resolved plan,
        List<Mapping> mappings, Input input, List<Item> dimensions, Budget budget) {
        var values = new ArrayList<AuxiliaryValue>();
        var used = new HashSet<String>();
        for (String role : entry.auxiliaryRoles()) {
            var mapping = select(mappings, AuxiliaryTarget.class, role, entry, plan, input, budget);
            String value = sample.auxiliaryValues().get(mapping.sourceDimensionCode());
            if (value == null || !used.add(mapping.dimensionCode())
                || dimensions.stream().noneMatch(item -> item.dimCode().equals(mapping.dimensionCode()))
                || dimensions.stream().noneMatch(item -> item.dimCode().equals(mapping.sourceDimensionCode()))) {
                throw invalid("辅助角色缺少完整的样例组合或出现重复目标维度：" + role);
            }
            // 样例值只在隔离的试算证据内使用，企业采用须从05解析本企真实值。
            values.add(new AuxiliaryValue(mapping.dimensionCode(), value));
        }
        return List.copyOf(values);
    }

    private static PlatformTrialSubject subject(PlatformTrialSubjectSource source, String code) {
        var candidates = source.subjects().stream().filter(item -> Objects.equals(item.subjectCode(), code)).toList();
        if (candidates.size() != 1) throw invalid("公共科目版本缺少唯一启用末级科目：" + code);
        return candidates.getFirst();
    }

    private static SampleInput sampleInput(Sample sample, Resolved plan, PlatformTrialSubjectSource source, LocalDate date) {
        String periodCode = YearMonth.from(date).toString();
        var headers = Map.<String, Object>of("periodId", sample.code() + "-" + periodCode, "periodCode", periodCode,
            "accountingDate", date, "carryMethod", sample.carryMethod(), "stageKey", sample.stageKey());
        // 平台公共科目沿04原目录键回查。样例不得分配冒充企业科目或原生操作的数值ID。
        var line = Map.<String, Object>of("sourceKind", sample.sourceKind(),
            "subjectVersionId", source.version().versionCode(), "subjectId", sample.sourceSubjectCode(),
            "currencyCode", sample.currencyCode(), "functionalAmount", sample.amount(), "originalAmount", sample.amount(),
            "direction", sample.sourceDirection().name());
        var fields = new HashMap<Field, Object>();
        headers.forEach((code, value) -> fields.put(new Field(Scope.HEADER, code), value));
        // 投影口径属于该规则版。样例只提供所选版明确声明的字段值。
        if (!Objects.toString(plan.inputProjectionMode(), "").isBlank()) {
            fields.put(new Field(Scope.HEADER, "inputProjectionMode"), plan.inputProjectionMode());
        }
        line.forEach((code, value) -> fields.put(new Field(Scope.LINE, code), value));
        for (Field field : plan.schema().fields().keySet()) {
            if (field.scope() == Scope.GROUP && line.containsKey(field.code())) fields.put(field, line.get(field.code()));
        }
        return new SampleInput(Map.copyOf(fields), line);
    }

    private static String groupKey(Sample sample, SampleInput input) {
        var group = JSON.createObjectNode().put("sampleCode", sample.code()).put("sampleSha256", sample.sha256());
        var tuple = group.putArray("fields");
        input.fields().entrySet().stream().filter(field -> field.getKey().scope() == Scope.GROUP)
            .sorted(Comparator.comparing(field -> field.getKey().code()))
            .forEach(field -> tuple.addObject().put("code", field.getKey().code()).put("value", field.getValue().toString()));
        return AccountingRulePresetSources.trialDefinitionDigest(group);
    }

    private record SampleInput(Map<Field, Object> fields, Map<String, Object> line) implements Input {
        @Override public Object field(Field field) { return fields.get(field); }

        @Override public Iterable<?> collectionField(String collection, String code) {
            return "lines".equals(collection) && line.containsKey(code) ? List.of(line.get(code)) : null;
        }
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }
}
