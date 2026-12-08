package com.fms.voucher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.common.exception.BusinessException;
import com.fms.subject.AccountingSubjectService.PlatformTrialSubjectSource;
import com.fms.voucher.AccountingRuleExpression.Budget;
import com.fms.voucher.AccountingRuleExpression.Field;
import com.fms.voucher.AccountingRuleExpression.Input;
import com.fms.voucher.AccountingRuleExpression.Scope;
import com.fms.voucher.AccountingRuleExpression.Type;
import com.fms.voucher.AccountingRulePresetSources.Resolved;
import com.fms.voucher.AccountingRuleTrial.AuxiliaryValue;
import com.fms.voucher.AccountingRuleTrial.Entry;
import com.fms.voucher.AccountingRuleTrial.Event;
import com.fms.voucher.AccountingRuleTrial.Side;
import com.fms.voucher.AccountingRuleTrial.Target;
import com.fms.voucher.PlatformAccountingMappingDefinition.AuxiliaryTarget;
import com.fms.voucher.PlatformAccountingMappingDefinition.Mapping;
import com.fms.voucher.PlatformAccountingMappingDefinition.SubjectTarget;
import com.fms.voucher.PlatformAssetPostingTrialSamples.Sample;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;

/** 单卡原确认用于平台首发试算，企业实际受理和制证沿11的正式出站事实。 */
final class PlatformAssetPostingTrialEvaluator {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String CURRENCY = "CNY";

    private PlatformAssetPostingTrialEvaluator() { }

    static ObjectNode evaluate(Sample sample, JsonNode registration, Resolved plan, List<Mapping> mappings,
                               PlatformTrialSubjectSource subjects, Set<String> dimensionCodes, JsonNode grouping) {
        JsonNode groupFields = grouping.path("fieldCodes");
        if (!grouping.isObject() || !(grouping.isEmpty() || grouping.size() == 1 && groupFields.isArray()
            && groupFields.isEmpty())) throw invalid("只支持按单卡确认原行分组");
        JsonNode facts = sample.facts();
        JsonNode header = facts.path("header");
        JsonNode line = facts.path("line");
        String subjectVersion = text(registration, "subjectVersionCode");
        if (!subjectVersion.equals(subjects.version().versionCode())
            || registration.path("subjectYear").asInt(-1) != subjects.version().year()
            || !text(registration, "code").equals(text(facts, "registrationCode"))) {
            throw invalid("样例与本次锁定的公共科目年度或版本不一致");
        }
        if (missing(header.path("confirmationId")) || missing(header.path("sourceVersion"))
            || missing(facts.path("sourceVersion")) || missing(line.path("sourceLineKey"))) {
            return rejected(facts, "MISSING_CONFIRMATION", JSON.createArrayNode());
        }
        String lineKey = text(line, "sourceLineKey");
        if (!text(facts, "sourceObjectId").equals(text(header, "confirmationId"))
            || !text(facts, "sourceVersion").equals(text(header, "sourceVersion"))
            || !lineKey.equals(text(facts, "sourceLineKey"))) throw invalid("样例的确认身份、事实版本或原行不一致");
        String assetCode = text(line, "categoryAssetSubjectCode");
        String counterpartCode = text(line, "confirmedCounterpartSubjectCode");
        if (!assetCode.equals(text(registration, "assetSubjectCode"))
            || !counterpartCode.equals(text(registration, "counterpartSubjectCode")) || assetCode.equals(counterpartCode)
            || !text(line, "categoryCode").equals(text(registration, "categoryCode"))) throw invalid("样例的两方原分类或确认科目不一致");
        requireSubject(subjects, assetCode);
        requireSubject(subjects, counterpartCode);
        // 隔离身份只验证样例内的两方绑定。科目资格只认上述锁定的04目录，不把样例ID作为目标。
        JsonNode bindings = registration.path("isolatedSubjectBindings");
        if (isolatedSubject(bindings, assetCode, subjectVersion).equals(isolatedSubject(bindings, counterpartCode, subjectVersion))) {
            throw invalid("样例两方科目未绑定各自的稳定隔离身份");
        }
        String amountText = text(line, "capitalizationValue");
        if (!amountText.equals(text(facts, "amount")) || !amountText.equals(text(registration, "capitalizationValue"))
            || !amountText.matches("(?:0|[1-9][0-9]{0,11})\\.[0-9]{6}") || "0.000000".equals(amountText)) {
            throw invalid("样例缺少单卡确认的六位资本化成本");
        }
        BigDecimal amount = new BigDecimal(amountText);
        verifyCapitalizationCost(registration.path("capitalizationCost"), amount);
        LocalDate accountingDate = LocalDate.parse(text(header, "accountingDate"));
        LocalDate confirmedDate = LocalDate.parse(text(header, "confirmedDate"));
        if (accountingDate.getYear() != subjects.version().year() || accountingDate.getMonthValue() != facts.path("month").asInt(-1)
            || !accountingDate.toString().equals(text(registration, "accountingDate"))
            || !confirmedDate.toString().equals(text(registration, "businessDate"))) throw invalid("样例使用了错误的确认或会计日期");
        var input = new SampleInput(Map.of(
            new Field(Scope.HEADER, "confirmedDate"), confirmedDate,
            new Field(Scope.HEADER, "accountingDate"), accountingDate,
            new Field(Scope.HEADER, "currencyCode"), CURRENCY), Map.of(
            "categoryCode", text(line, "categoryCode"), "capitalizationValue", amount,
            "categoryAssetSubjectCode", assetCode, "confirmedCounterpartSubjectCode", counterpartCode));
        var budget = new Budget();
        var targets = new ArrayList<Target>();
        var sides = EnumSet.noneOf(Side.class);
        var missingAuxiliary = JSON.createArrayNode();
        for (Entry entry : plan.plan().entries().values()) {
            if (!entry.matches(input, budget)) continue;
            if (!sides.add(entry.side())) throw invalid("同一确认行的借方或贷方重复命中分录");
            var subject = select(mappings, SubjectTarget.class, entry.accountRole(), entry, plan, input, budget, registration);
            boolean assetSide = entry.side() == Side.DEBIT;
            String kind = assetSide ? "ASSET_CATEGORY_SUBJECT" : "ASSET_CONFIRMED_COUNTERPART";
            if (!kind.equals(subject.sourceScopeKind()) || !"EVENT_SOURCE_SUBJECT".equals(subject.mode())
                || subject.subjectCode() != null || subject.sourceScopeSubjectCode() != null
                || subject.subjectYear() != subjects.version().year() || !subjectVersion.equals(subject.subjectVersionCode())) {
                throw invalid("资产侧或对方侧科目映射未按原确认及确切科目版取值");
            }
            String subjectCode = assetSide ? assetCode : counterpartCode;
            List<AuxiliaryValue> auxiliary = auxiliaryValues(facts, registration, entry, plan, mappings, input, budget,
                subjectCode, dimensionCodes, missingAuxiliary);
            targets.add(new Target(entry.key(), entry.grain(), lineKey, sample.sha256(), lineKey, subjectCode, CURRENCY,
                amount, input, auxiliary));
        }
        if (!sides.equals(EnumSet.allOf(Side.class))) throw invalid("样例没有命中完整的一借一贷");
        // 反例的候选选码仅用于验证错误选择会被拒绝，绝不参与实际制证目标取值。
        JsonNode proposals = facts.path("trialTargets");
        String proposedAsset = text(proposals, "assetSubjectCode");
        String proposedCounterpart = text(proposals, "counterpartSubjectCode");
        requireSubject(subjects, proposedAsset);
        requireSubject(subjects, proposedCounterpart);
        if (!assetCode.equals(proposedAsset)) {
            return rejected(facts, "ASSET_SUBJECT_SOURCE_MISMATCH", missingAuxiliary);
        }
        if (!counterpartCode.equals(proposedCounterpart)) {
            return rejected(facts, "COUNTERPART_SUBJECT_SOURCE_MISMATCH", missingAuxiliary);
        }
        if (!missingAuxiliary.isEmpty()) return rejected(facts, "MISSING_REQUIRED_AUXILIARY", missingAuxiliary);
        var calculation = AccountingRuleTrial.calculateCarryForward(plan.plan(), new Event(accountingDate, input, targets), budget);
        calculation.requireBalanced();
        return balanced(facts, calculation);
    }

    private static void verifyCapitalizationCost(JsonNode cost, BigDecimal confirmed) {
        BigDecimal capitalizableTax = costComponent(cost, "capitalizableTaxAmount");
        BigDecimal deductibleTax = costComponent(cost, "deductibleTaxAmount");
        BigDecimal tax = costComponent(cost, "taxAmount");
        // 可抵扣税只参与总税额核对，不计入同次确认的固定资产成本。
        BigDecimal capitalized = costComponent(cost, "originalValue").add(capitalizableTax)
            .add(costComponent(cost, "freightAmount")).add(costComponent(cost, "installationAmount"))
            .add(costComponent(cost, "otherCapitalizableAmount"));
        if (!capitalized.equals(confirmed) || !capitalizableTax.add(deductibleTax).equals(tax)) {
            throw invalid("样例资本化成本或税额与确认分项不一致");
        }
    }

    private static BigDecimal costComponent(JsonNode cost, String field) {
        String value = text(cost, field);
        if (!value.matches("(?:0|[1-9][0-9]{0,11})\\.[0-9]{6}")) throw invalid("样例成本分项必须是六位非负金额");
        return new BigDecimal(value);
    }

    private static List<AuxiliaryValue> auxiliaryValues(JsonNode facts, JsonNode registration, Entry entry, Resolved plan,
        List<Mapping> mappings, Input input, Budget budget, String subjectCode, Set<String> dimensionCodes, ArrayNode missingAuxiliary) {
        JsonNode requirements = facts.path("subjectAuxiliaryRequirements");
        if (!"COMPLETE".equals(text(requirements, "completeness"))) throw invalid("样例缺少各科目完整的辅助维度证明");
        Set<String> required = dimensions(requirements.path("requiredBySubject").path(subjectCode), dimensionCodes);
        Set<String> allowed = dimensions(requirements.path("allowedBySubject").path(subjectCode), dimensionCodes);
        if (!allowed.containsAll(required)) throw invalid("辅助必填类型不在本方允许的类型中");
        JsonNode original = facts.path("sourceCombinations").path(subjectCode);
        if (!original.isObject()) throw invalid("样例缺少本方完整的原辅助组合");
        var sourceDimensions = new HashSet<String>();
        original.fields().forEachRemaining(field -> {
            String dimension = field.getKey();
            String value = field.getValue().textValue();
            if (!allowed.contains(dimension) || value == null || !value.startsWith("TRIAL-")
                || !value.equals(text(registration.path("auxiliaryValues"), dimension))) {
                throw invalid("本方原辅助值未经登记或超出允许维度");
            }
            sourceDimensions.add(dimension);
        });
        var mapped = new HashSet<String>();
        var consumed = new HashSet<String>();
        var present = new HashSet<String>();
        var values = new ArrayList<AuxiliaryValue>();
        for (String role : entry.auxiliaryRoles()) {
            var target = select(mappings, AuxiliaryTarget.class, role, entry, plan, input, budget, registration);
            if (!dimensionCodes.contains(target.dimensionCode()) || !dimensionCodes.contains(target.sourceDimensionCode())
                || !mapped.add(target.dimensionCode())) throw invalid("辅助角色未绑定确切05类型或目标重复");
            // 只从本方已冻结的组合取值。合法不要求该辅助时，缺值不回填登记中的合成值。
            String value = original.path(target.sourceDimensionCode()).textValue();
            if (value == null) continue;
            if (!allowed.contains(target.dimensionCode()) || !consumed.add(target.sourceDimensionCode())) {
                throw invalid("辅助映射超出本方允许范围或重复采用原组合值");
            }
            present.add(target.dimensionCode());
            values.add(new AuxiliaryValue(target.dimensionCode(), value));
        }
        if (!mapped.containsAll(required) || !consumed.equals(sourceDimensions)) throw invalid("辅助映射未覆盖本方必填类型及原组合");
        required.stream().filter(code -> !present.contains(code)).sorted().forEach(code ->
            missingAuxiliary.addObject().put("subjectCode", subjectCode).put("dimensionCode", code));
        return values;
    }

    static <T extends PlatformAccountingMappingDefinition.Target> T select(List<Mapping> mappings, Class<T> type,
        String role, Entry entry, Resolved plan, Input input, Budget budget, JsonNode registration) {
        T selected = null;
        for (Mapping mapping : mappings) {
            if (!role.equals(mapping.roleKey()) || !type.isInstance(mapping.target())) continue;
            if (!mapping.standard().name().equals(text(registration, "standard"))) throw invalid("映射准则与样例不一致");
            var expression = AccountingRuleExpression.compile(AccountingRuleExpressionDecoder.decode(mapping.conditions()),
                Type.BOOLEAN, entry.grain(), plan.schema());
            if (!expression.condition(input, budget)) continue;
            if (selected != null) throw invalid("同一分录角色命中多个映射");
            selected = type.cast(mapping.target());
        }
        if (selected == null) throw invalid("分录角色缺少适用映射");
        return selected;
    }

    private static ObjectNode balanced(JsonNode facts, AccountingRuleTrial.Calculation calculation) {
        JsonNode expected = facts.path("expected");
        if (!"BALANCED".equals(text(facts, "result")) || calculation.allTargetsZero()
            || calculation.groups().size() != 1 || calculation.groups().size() != expected.path("voucherGroupCount").asInt(-1)
            || !expected.path("missingRequiredAuxiliary").isEmpty()) throw invalid("实际凭证组与登记样例不符");
        var result = JSON.createObjectNode().put("outcome", "BALANCED");
        var groups = result.putArray("groups");
        var comparable = JSON.createArrayNode();
        for (var group : calculation.groups()) {
            var entries = groups.addObject().put("groupKey", group.key())
                .put("difference", sixPlaces(group.difference())).putArray("entries");
            for (var line : group.lines()) {
                var target = line.target();
                if (line.functionalAmount().signum() <= 0 || target.originalAmount().signum() <= 0) {
                    throw invalid("入账分录缺少正向原币及本位币金额");
                }
                var row = JSON.createObjectNode().put("sourceLineKey", target.sourceUnitKey())
                    .put("subjectCode", target.subjectKey()).put("direction", line.side().name())
                    .put("originalAmount", sixPlaces(target.originalAmount())).put("functionalAmount", sixPlaces(line.functionalAmount()));
                var probeValues = row.putObject("auxiliaryValues");
                var entry = row.deepCopy().put("currencyCode", target.currencyCode());
                var proofValues = entry.putArray("auxiliaryValues");
                for (var value : target.auxiliaryValues()) {
                    probeValues.put(value.dimCode(), value.valueKey());
                    proofValues.addObject().put("dimensionCode", value.dimCode()).put("sampleValueKey", value.valueKey());
                }
                comparable.add(row);
                entries.add(entry);
            }
        }
        if (!comparable.equals(expected.path("voucherLines"))) throw invalid("实际原行、两方科目、金额或辅助组合与登记样例不符");
        return result;
    }

    private static ObjectNode rejected(JsonNode facts, String reason, ArrayNode missingAuxiliary) {
        JsonNode expected = facts.path("expected");
        if (!"REJECTED".equals(text(facts, "result")) || !reason.equals(text(expected, "reason"))
            || expected.path("voucherGroupCount").asInt(-1) != 0 || !expected.path("voucherLines").isEmpty()
            || !missingAuxiliary.equals(expected.path("missingRequiredAuxiliary"))) throw invalid("实际拒绝原因与登记样例不符");
        var result = JSON.createObjectNode().put("outcome", "REJECTED").put("failureReason", reason);
        result.putArray("groups");
        if (!missingAuxiliary.isEmpty()) result.set("missingRequiredAuxiliary", missingAuxiliary);
        return result;
    }

    private static Set<String> dimensions(JsonNode codes, Set<String> dimensionCodes) {
        if (!codes.isArray()) throw invalid("样例缺少科目的辅助类型清单");
        var result = new HashSet<String>();
        for (JsonNode item : codes) {
            String code = item.textValue();
            if (code == null || !dimensionCodes.contains(code) || !result.add(code)) throw invalid("辅助类型未登记或重复");
        }
        return result;
    }

    private static String isolatedSubject(JsonNode bindings, String code, String version) {
        JsonNode binding = bindings.path(code);
        String id = text(binding, "stableSubjectId");
        if (!version.equals(text(binding, "subjectVersionCode")) || !id.matches("[1-9][0-9]{0,18}")) {
            throw invalid("样例科目未绑定同年度版本及稳定隔离身份");
        }
        return id;
    }

    private static void requireSubject(PlatformTrialSubjectSource subjects, String code) {
        if (subjects.subjects().stream().filter(subject -> code.equals(subject.subjectCode())).count() != 1) {
            throw invalid("确切公共科目版缺少唯一启用末级科目");
        }
    }

    private static String sixPlaces(BigDecimal amount) {
        return amount.setScale(6, RoundingMode.UNNECESSARY).toPlainString();
    }

    private static boolean missing(JsonNode node) {
        return node.isMissingNode() || node.isNull();
    }

    private static String text(JsonNode node, String field) {
        String result = node.path(field).textValue();
        if (result == null || result.isBlank()) throw invalid("样例缺少可核字段 " + field);
        return result;
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(4002, "平台资产入账规则试算失败：" + message, HttpStatus.BAD_REQUEST);
    }

    private record SampleInput(Map<Field, Object> header, Map<String, Object> line) implements Input {
        @Override public Object field(Field field) {
            return switch (field.scope()) {
                case HEADER -> header.get(field);
                case LINE -> line.get(field.code());
                case GROUP -> null;
            };
        }

        @Override public Iterable<?> collectionField(String collection, String code) {
            return "lines".equals(collection) && line.containsKey(code) ? List.of(line.get(code)) : null;
        }
    }
}
