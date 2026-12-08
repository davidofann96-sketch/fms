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
import com.fms.voucher.AccountingRulePresetSources.Resolved;
import com.fms.voucher.AccountingRuleTrial.AuxiliaryValue;
import com.fms.voucher.PlatformAccountingMappingDefinition.AuxiliaryTarget;
import com.fms.voucher.PlatformAccountingMappingDefinition.Mapping;
import com.fms.voucher.PlatformAccountingMappingDefinition.SubjectTarget;
import com.fms.voucher.PlatformFundTrialFacts.Action;
import com.fms.voucher.PlatformFundTrialFacts.Authority;
import com.fms.voucher.PlatformFundTrialFacts.Effect;
import com.fms.voucher.PlatformFundTrialFacts.Role;
import com.fms.voucher.PlatformFundTrialSamples.Binding;
import com.fms.voucher.PlatformFundTrialSamples.Sample;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;

/** 资金专属来源核验后，继续使用统一解释器实际求分录。 */
final class PlatformFundTrialEvaluator {
    private static final ObjectMapper JSON = new ObjectMapper();

    /** 来自同事务内锁定的事件、映射、科目和展示配置。 */
    record Model(Action action, Binding binding, String templateCode, String voucherTypeCode,
                 Map<Role, String> sourceScopes, Set<String> cashBankAccounts) { }

    private PlatformFundTrialEvaluator() { }

    static ObjectNode evaluate(Sample sample, Model model, Resolved plan, List<Mapping> mappings,
                               PlatformTrialSubjectSource subjects, Set<String> dimensionCodes, JsonNode grouping) {
        return evaluate(sample, model, plan, mappings, subjects, dimensionCodes, grouping, new HashSet<>());
    }

    static ObjectNode evaluate(Sample sample, Model model, Resolved plan, List<Mapping> mappings,
                               PlatformTrialSubjectSource subjects, Set<String> dimensionCodes, JsonNode grouping,
                               Set<String> usedAuxiliaryTypes) {
        var confirmation = sample.facts();
        var template = plan.template();
        var groupedBy = grouping.path("fieldCodes");
        if (!sample.binding().equals(model.binding()) || confirmation.action() != model.action()
            || subjects.version().year() != confirmation.accountingDate().getYear() || template == null
            || !model.templateCode().equals(template.templateCode())
            || !model.voucherTypeCode().equals(template.definition().voucherTypeCode())
            || !grouping.isObject() || !(grouping.isEmpty() || grouping.size() == 1 && groupedBy.isArray() && groupedBy.isEmpty())
            || plan.plan().entries().values().stream().anyMatch(entry -> entry.grain() != Grain.LINE)) {
            throw invalid("资金样例、事件版、展示版或凭证分组不匹配");
        }

        var proof = JSON.createObjectNode().put("fundEventRef", confirmation.eventId()).put("fundVersion", confirmation.version())
            .put("confirmationRef", confirmation.confirmationEvidenceRef());
        proof.putObject("displaySource").put("templateCode", template.templateCode()).put("presetId", template.presetId())
            .put("versionNo", template.sourceVersionNo()).put("configurationSha256",
                AccountingRulePresetSources.trialDefinitionDigest(template.definition().toJson(JSON)));
        var groups = proof.putArray("groups");
        var trial = PlatformFundTrialFacts.read(confirmation);
        if (trial.rejection() != null || trial.linked() != null) {
            return verifyZero(sample, trial, proof);
        }

        var budget = new Budget();
        var standards = JSON.createObjectNode().put("standard", confirmation.standard().name());
        var header = Map.<String, Object>of("accountingDate", confirmation.accountingDate(), "fundDate", confirmation.accountingDate(),
            "currencyCode", confirmation.money().currency(), "fundScene", confirmation.action().name(),
            "baseCurrencyCode", confirmation.money().functionalCurrency());
        var projected = trial.effects().stream().map(PlatformFundTrialEvaluator::fields).toList();
        var targets = new ArrayList<AccountingRuleTrial.Target>();
        var factsBySource = new LinkedHashMap<String, Effect>();
        for (int index = 0; index < trial.effects().size(); index++) {
            var effect = trial.effects().get(index);
            var selection = effect.selection();
            if (!subjects.version().versionCode().equals(selection.subjectVersionCode())
                || subjects.subjects().stream().filter(leaf -> selection.subjectCode().equals(leaf.subjectCode())).count() != 1
                || effect.role() != Role.CONFIRMED_COUNTERPART && !model.cashBankAccounts().contains(selection.subjectCode())
                || !model.binding().auxiliaryVersionNo().equals(selection.auxiliaryVersionNo())) {
                throw invalid("资金科目或辅助依据与锁定的 04／05 版本不符");
            }

            var input = new FundInput(header, projected.get(index), projected);
            var matched = plan.plan().entries().values().stream().filter(entry -> entry.matches(input, budget)).toList();
            if (matched.size() != 1) throw invalid("资金原行没有唯一命中该场景的分录规则");
            var entry = matched.getFirst();
            var mapping = PlatformAssetPostingTrialEvaluator.select(mappings, SubjectTarget.class, entry.accountRole(),
                entry, plan, input, budget, standards);
            String scope = model.sourceScopes().get(effect.role());
            if (entry.side() != effect.side() || scope == null || !scope.equals(mapping.sourceScopeKind())
                || !"EVENT_SOURCE_SUBJECT".equals(mapping.mode()) || mapping.subjectYear() != selection.subjectYear()
                || !selection.subjectVersionCode().equals(mapping.subjectVersionCode())) {
                throw invalid("资金分录方向、实际账户或已确认对方的科目映射不符");
            }

            var auxiliary = new ArrayList<AuxiliaryValue>();
            var seenSource = new HashSet<String>();
            var seenTarget = new HashSet<String>();
            for (String role : entry.auxiliaryRoles()) {
                var bound = PlatformAssetPostingTrialEvaluator.select(mappings, AuxiliaryTarget.class, role, entry,
                    plan, input, budget, standards);
                if (!model.binding().auxiliaryVersionNo().equals(bound.auxiliaryVersionNo())
                    || !dimensionCodes.contains(bound.sourceDimensionCode()) || !dimensionCodes.contains(bound.dimensionCode())
                    || !seenSource.add(bound.sourceDimensionCode()) || !seenTarget.add(bound.dimensionCode())) {
                    throw invalid("资金辅助组合缺少唯一适用的 05 来源");
                }
                String value = selection.auxiliaryValues().get(bound.sourceDimensionCode());
                if (value != null) {
                    auxiliary.add(new AuxiliaryValue(bound.dimensionCode(), value));
                    usedAuxiliaryTypes.add(bound.dimensionCode());
                    usedAuxiliaryTypes.add(bound.sourceDimensionCode());
                }
            }
            var actualDimensions = new HashSet<String>();
            auxiliary.forEach(value -> actualDimensions.add(value.dimCode()));
            if (!seenSource.containsAll(selection.auxiliaryValues().keySet())
                || !actualDimensions.containsAll(selection.requiredDimensions())) {
                throw invalid("资金分录未保全已选组合或缺少必填维度");
            }
            targets.add(new AccountingRuleTrial.Target(entry.key(), Grain.LINE, effect.sourceKey(), effect.evidenceRef(),
                confirmation.eventId(), selection.subjectCode(), effect.money().currency(), effect.money().amount(), input, auxiliary));
            factsBySource.put(effect.sourceKey(), effect);
        }

        var calculation = AccountingRuleTrial.calculateCarryForward(plan.plan(),
            new AccountingRuleTrial.Event(confirmation.accountingDate(), new FundInput(header, Map.of(), projected), targets), budget);
        calculation.requireBalanced();
        var expected = sample.expected();
        if (calculation.allTargetsZero() || calculation.groups().size() != 1
            || !"TRIAL_VOUCHER".equals(expected.path("outcome").textValue()) || expected.path("expectedVoucherCount").intValue() != 1) {
            throw invalid("资金解释器的凭证基数与已登记样例不符");
        }
        var group = calculation.groups().getFirst();
        var output = groups.addObject().put("groupKey", group.key()).put("difference", six(group.difference())).putArray("entries");
        var comparison = JSON.createArrayNode();
        for (var line : group.lines()) {
            var target = line.target();
            var effect = factsBySource.remove(target.sourceUnitKey());
            if (effect == null || effect.side() != line.side() || line.functionalAmount().compareTo(effect.money().functionalAmount()) != 0) {
                throw invalid("资金解释器金额或原行与冻结的实际账户腿不符");
            }
            var row = comparison.addObject().put("subjectCode", target.subjectKey()).put("amount", six(line.functionalAmount()))
                .put("side", line.side().name());
            var values = row.putArray("auxiliary");
            target.auxiliaryValues().stream().sorted(java.util.Comparator.comparing(AuxiliaryValue::dimCode))
                .forEach(value -> values.addObject().put("dimCode", value.dimCode()).put("valueRef", value.valueKey()));
            output.add(row.deepCopy().put("sourceLineKey", target.sourceUnitKey()).put("sourceEvidenceRef", target.sourceEvidenceRef())
                .put("currencyCode", target.currencyCode()).put("originalAmount", six(target.originalAmount())));
        }
        if (!factsBySource.isEmpty() || !comparison.equals(expected.path("lines"))) {
            throw invalid("资金试算实际借贷、科目或辅助组合与独立预期不符");
        }
        verifyPresentation(model.action(), expected, proof);
        return proof.put("outcome", "BALANCED");
    }

    private static ObjectNode verifyZero(Sample sample, PlatformFundTrialFacts.Trial trial, ObjectNode proof) {
        var expected = sample.expected();
        if (!expected.path("expectedVoucherCount").isInt() || expected.path("expectedVoucherCount").intValue() != 0
            || !expected.path("lines").isArray() || !expected.path("lines").isEmpty()) {
            throw invalid("资金未生成凭证，但样例未登记无影响结果");
        }
        if (trial.rejection() != null) {
            String reason = trial.rejection().name();
            if (!"BLOCKED".equals(expected.path("outcome").textValue()) || !reason.equals(expected.path("reason").textValue())) {
                throw invalid("资金试算拒绝原因与独立预期不符");
            }
            return proof.put("outcome", "REJECTED").put("reason", reason);
        }
        var authority = sample.facts().resolution().authority();
        boolean posted = authority == Authority.LINKED_VOUCHER;
        String reason = posted ? "EXISTING_POSTED_IMPACT" : "EXISTING_UPSTREAM_IMPACT";
        if (!"LINK_ONLY".equals(expected.path("outcome").textValue()) || !reason.equals(expected.path("reason").textValue())
            || !trial.linked().objectId().equals(expected.path(posted ? "linkedVoucherRef" : "linkedAuthorityRef").textValue())) {
            throw invalid("资金试算关联的原会计影响与独立预期不符");
        }
        var source = proof.putObject("linkedSource").put("authority", authority.name()).put("objectRef", trial.linked().objectId())
            .put("objectVersion", trial.linked().objectVersion()).put("resolutionEvidenceRef", sample.facts().resolution().evidenceRef());
        var legs = source.putObject("accountLegs");
        trial.linked().matchedLegs().forEach(legs::put);
        return proof.put("outcome", "LINK_ONLY").put("reason", reason);
    }

    private static Map<String, Object> fields(Effect effect) {
        return Map.of("effectRole", effect.role().name(), "effectDirection", effect.side().name(),
            "effectAmount", effect.money().functionalAmount(), "sourceLineKey", effect.sourceKey(),
            "originalAmount", effect.money().amount(), "baseAmount", effect.money().functionalAmount());
    }

    private static void verifyPresentation(Action action, JsonNode expected, ObjectNode proof) {
        String word = switch (action) { case RECEIPT -> "收"; case PAYMENT -> "付"; case TRANSFER -> "转"; };
        String label = switch (action) { case RECEIPT -> "普通收款"; case PAYMENT -> "普通付款"; case TRANSFER -> "内部转账"; };
        if (!word.equals(expected.path("voucherWord").textValue()) || !label.equals(expected.path("templateDisplayName").textValue())) {
            throw invalid("资金展示用途与试算预期不一致");
        }
        proof.put("voucherWord", word);
    }

    private record FundInput(Map<String, Object> header, Map<String, Object> line,
                             List<Map<String, Object>> lines) implements Input {
        @Override public Object field(Field field) {
            return switch (field.scope()) {
                case HEADER -> header.get(field.code());
                case LINE -> line.get(field.code());
                case GROUP -> null;
            };
        }

        @Override public Iterable<?> collectionField(String collection, String field) {
            if (!"lines".equals(collection)) throw invalid("资金规则引用未登记的明细集合");
            return lines.stream().map(row -> row.get(field)).toList();
        }
    }

    private static String six(BigDecimal amount) { return amount.setScale(6, RoundingMode.UNNECESSARY).toPlainString(); }

    private static BusinessException invalid(String message) {
        return new BusinessException(52033, message, HttpStatus.CONFLICT);
    }
}
