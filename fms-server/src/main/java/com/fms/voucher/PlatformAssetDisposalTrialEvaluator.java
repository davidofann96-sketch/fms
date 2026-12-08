package com.fms.voucher;

import static com.fms.voucher.PlatformAssetDisposalTrialFacts.invalid;
import static com.fms.voucher.PlatformAssetDisposalTrialFacts.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.subject.AccountingSubjectService.PlatformTrialSubject;
import com.fms.subject.AccountingSubjectService.PlatformTrialSubjectSource;
import com.fms.voucher.AccountingRuleExpression.Budget;
import com.fms.voucher.AccountingRuleExpression.Field;
import com.fms.voucher.AccountingRuleExpression.Grain;
import com.fms.voucher.AccountingRuleExpression.Input;

import com.fms.voucher.AccountingRulePresetSources.Resolved;
import com.fms.voucher.AccountingRuleTrial.AuxiliaryValue;
import com.fms.voucher.AccountingRuleTrial.Side;
import com.fms.voucher.PlatformAccountingMappingDefinition.AuxiliaryTarget;
import com.fms.voucher.PlatformAccountingMappingDefinition.Mapping;
import com.fms.voucher.PlatformAccountingMappingDefinition.SubjectTarget;
import com.fms.voucher.PlatformAssetDisposalTrialEvidence.Effect;
import com.fms.voucher.PlatformAssetDisposalTrialSamples.Sample;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 用同一 07 解释器验证处置规则，资产事实和候选预期均来自隔离登记。 */
final class PlatformAssetDisposalTrialEvaluator {
    private static final ObjectMapper JSON = new ObjectMapper();
    record DisplaySource(String templateCode, String presetId, String versionNo, String configurationSha256) { }

    private PlatformAssetDisposalTrialEvaluator() { }

    static DisplaySource displaySource(Resolved plan) {
        var template = plan.template();
        if (template == null || template.definition() == null) throw invalid("处置试算缺少确切展示版本");
        var definition = template.definition();
        if (!"GL".equals(definition.voucherTypeCode()) || !"固定资产".equals(definition.businessModule())
            || !"资产处置".equals(definition.businessType())) throw invalid("处置试算展示版本的业务范围或凭证类型不符");
        return new DisplaySource(template.templateCode(), template.presetId(), template.sourceVersionNo(),
            AccountingRulePresetSources.trialDefinitionDigest(template.definition().toJson(JSON)));
    }

    /** 原发布证明只使用已锁实的生产映射，隔离样例配置依旧仅用于解释器验证。 */
    static ObjectNode requirePublishedGainLoss(Resolved plan, List<Mapping> mappings,
                                              PlatformTrialSubjectSource subjects, String disposalMethod) {
        if (plan.mappings().size() != mappings.size()) throw invalid("处置规则缺少确切的已锁损益映射");
        ObjectNode evidence = null;
        for (int index = 0; index < mappings.size(); index++) {
            var mapping = mappings.get(index);
            if (!(mapping.target() instanceof SubjectTarget target)
                || !PlatformAccountingMappingDefinition.DISPOSAL_GAIN_LOSS_SCOPE.equals(target.sourceScopeKind())) continue;
            var locked = plan.mappings().get(index);
            if (evidence != null || !"SUBJECT_MAPPING_PRESET".equals(locked.recordType())
                || !mapping.roleKey().equals(text(locked.definition(), "roleKey"))
                || !mapping.standard().name().equals(text(locked.definition(), "accountingStandard"))
                || !mapping.conditions().equals(locked.definition().path("conditions"))
                || !disposalMethod.equals(PlatformAccountingMappingDefinition.dispositionMethod(mapping.conditions()))) {
                throw invalid("处置规则的实际损益配置须唯一绑定同一准则与处置方式");
            }
            PlatformAccountingMappingDefinition.requireDisposalGainLossSubjects(target, subjects);
            var selection = target.disposalGainLoss();
            JsonNode lockedTarget = locked.definition().path("target");
            JsonNode lockedScope = lockedTarget.path("sourceScope");
            if (target.subjectYear() != lockedTarget.path("subjectYear").intValue()
                || !target.subjectVersionCode().equals(text(lockedTarget, "subjectVersionCode"))
                || !target.sourceScopeKind().equals(text(lockedScope, "kind"))
                || !selection.gainSubjectCode().equals(text(lockedScope, "gainSubjectCode"))
                || !selection.lossSubjectCode().equals(text(lockedScope, "lossSubjectCode"))) {
                throw invalid("处置损益所选科目与所锁映射正文不一致");
            }
            evidence = JSON.createObjectNode().put("presetId", locked.presetId()).put("versionNo", locked.versionNo())
                .put("sourceRevision", locked.sourceRevision()).put("mappingCode", locked.templateCode())
                .put("configurationSha256", locked.contentSha256()).put("accountingStandard", mapping.standard().name())
                .put("disposalMethod", disposalMethod).put("subjectYear", subjects.version().year())
                .put("subjectVersionCode", subjects.version().versionCode())
                .put("subjectVersionSha256", subjects.version().sourceRevision())
                .put("gainSubjectCode", selection.gainSubjectCode()).put("lossSubjectCode", selection.lossSubjectCode())
                .put("gainDirection", "CREDIT").put("lossDirection", "DEBIT");
        }
        if (evidence == null) throw invalid("处置规则缺少已发布的收益、损失科目配置");
        return evidence;
    }

    static ObjectNode evaluate(Sample sample, JsonNode registration, Resolved plan, List<Mapping> mappings,
                               PlatformTrialSubjectSource subjects, Set<String> dimensionCodes, JsonNode grouping,
                               DisplaySource display) {
        requireScope(sample, registration, plan, subjects, grouping, display);
        var roles = registration.path("isolatedSubjectsByRole");
        var facts = PlatformAssetDisposalTrialFacts.read(sample.facts(), text(sample.facts().path("header"), "disposalMethod"),
            text(roles, "CLEARING"));
        if (facts.date().getYear() != subjects.version().year()) throw invalid("处置会计日期超出锁定科目年度");
        if (mappings.stream().map(Mapping::target).filter(AuxiliaryTarget.class::isInstance)
            .map(AuxiliaryTarget.class::cast).map(AuxiliaryTarget::auxiliaryVersionNo).distinct().count() != 1) {
            throw invalid("处置试算须使用同一确切 05 公共版");
        }
        if (facts.cashSourceUnknown()) {
            return PlatformAssetDisposalTrialEvidence.reject(sample, "BLOCKED_UNVERIFIED_FUNDS", display);
        }

        var gainConfig = sample.mappingOverride().isMissingNode()
            ? registration.path("isolatedGainLossConfiguration") : sample.mappingOverride();
        String gainSubject = null;
        if (facts.gainOrLoss().signum() != 0) {
            if (gainConfig.isMissingNode() || gainConfig.isNull()) {
                return PlatformAssetDisposalTrialEvidence.reject(sample, "GAIN_LOSS_MAPPING_NOT_FOUND", display);
            }
            gainSubject = requireGainConfiguration(gainConfig, facts, registration);
            var leaf = subject(subjects, gainSubject);
            if (leaf == null || !"损益".equals(leaf.category())) {
                return PlatformAssetDisposalTrialEvidence.reject(sample, "GAIN_LOSS_SUBJECT_OUT_OF_SCOPE", display);
            }
            if (!gainSubject.equals(text(roles, "DISPOSAL_GAIN_LOSS"))) throw invalid("隔离损益科目与登记范围不符");
        }
        var evidence = new PlatformAssetDisposalTrialEvidence(facts, registration, gainSubject);
        var header = Map.<String, Object>of("disposalMethod", facts.method(), "confirmationDate", facts.date(),
            "accountingDate", facts.date(), "currencyCode", facts.currency());
        var allInputs = evidence.effects().stream().map(effect -> effect.fields(facts)).toList();
        var budget = new Budget();
        var targets = new ArrayList<AccountingRuleTrial.Target>();
        for (int index = 0; index < evidence.effects().size(); index++) {
            var effect = evidence.effects().get(index);
            requireSubject(subjects, effect.role(), effect.subject());
            var input = new DisposalInput(header, allInputs.get(index), allInputs);
            var matches = plan.plan().entries().values().stream().filter(entry -> entry.matches(input, budget)).toList();
            if (matches.size() != 1) throw invalid("处置原成分未唯一命中该方式的分录规则");
            var entry = matches.getFirst();
            var binding = PlatformAssetPostingTrialEvaluator.select(mappings, SubjectTarget.class,
                entry.accountRole(), entry, plan, input, budget, registration);
            if (entry.side() != effect.side() || !("ASSET_DISPOSAL_" + effect.role()).equals(binding.sourceScopeKind())
                || !"EVENT_SOURCE_SUBJECT".equals(binding.mode())
                || binding.subjectYear() != subjects.version().year()
                || !subjects.version().versionCode().equals(binding.subjectVersionCode())) {
                throw invalid("处置分录方向或 04 科目来源与冻结原成分不符");
            }
            var originalValues = effect.combination();
            var required = registration.path("subjectAuxiliaryRequirements").path("requiredByRole").path(effect.role());
            if (!required.isArray()) throw invalid("处置样例缺少对应科目的 05 组合要求");
            var auxiliary = new ArrayList<AuxiliaryValue>();
            var consumed = new HashSet<String>();
            var used = new HashSet<String>();
            for (String role : entry.auxiliaryRoles()) {
                var mapping = PlatformAssetPostingTrialEvaluator.select(mappings, AuxiliaryTarget.class,
                    role, entry, plan, input, budget, registration);
                String source = mapping.sourceDimensionCode();
                String target = mapping.dimensionCode();
                if (!dimensionCodes.contains(source) || !dimensionCodes.contains(target)
                    || !consumed.add(source) || !used.add(target)) throw invalid("处置辅助映射缺少唯一的同版 05 类型");
                if (originalValues.has(source)) auxiliary.add(new AuxiliaryValue(target, text(originalValues, source)));
            }
            var present = new HashSet<String>();
            auxiliary.forEach(value -> present.add(value.dimCode()));
            var sourceKeys = new HashSet<String>();
            originalValues.fieldNames().forEachRemaining(sourceKeys::add);
            if (!consumed.containsAll(sourceKeys)
                || java.util.stream.StreamSupport.stream(required.spliterator(), false)
                    .anyMatch(value -> !value.isTextual() || !present.contains(value.textValue()))) {
                throw invalid("处置辅助映射没有保全原组合或满足必填类型");
            }
            targets.add(new AccountingRuleTrial.Target(entry.key(), Grain.LINE, effect.unit(), effect.evidenceRef(),
                effect.group(), effect.subject(), facts.currency(), effect.amount(), input, auxiliary));
        }
        var calculation = AccountingRuleTrial.calculateCarryForward(plan.plan(),
            new AccountingRuleTrial.Event(facts.date(), new DisposalInput(header, Map.of(), allInputs), targets), budget);
        calculation.requireBalanced();
        return evidence.verify(sample, calculation, display, subjects);
    }

    private static void requireScope(Sample sample, JsonNode registration, Resolved plan,
                                     PlatformTrialSubjectSource subjects, JsonNode grouping, DisplaySource display) {
        String method = text(sample.facts().path("header"), "disposalMethod");
        String standard = text(registration, "standard");
        String template = PlatformAssetDisposalTrialSamples.templateCode(method);
        String registrationCode = ("enterprise".equals(standard) ? "GENERAL-" : "SMALL-") + template.replace('_', '-');
        JsonNode groupFields = grouping.path("fieldCodes");
        JsonNode requirements = registration.path("subjectAuxiliaryRequirements");
        if (!"COMPLETE".equals(text(requirements, "completeness"))
            || !"LISTED_BOUND_ROLES".equals(text(requirements, "scope"))
            || !requirements.path("requiredByRole").isObject()) {
            throw invalid("处置试算未取得所用科目的完整 05 组合要求");
        }
        if (!Set.of("enterprise", "small").contains(standard)
            || !registrationCode.equals(text(registration, "code"))
            || !registrationCode.equals(text(sample.facts(), "registrationCode"))
            || registration.path("subjectYear").intValue() != subjects.version().year()
            || !subjects.version().versionCode().equals(text(registration, "subjectVersionCode"))
            || !plan.plan().entries().values().stream().allMatch(entry -> entry.grain() == Grain.LINE)
            || !grouping.isObject() || !(grouping.isEmpty()
                || grouping.size() == 1 && groupFields.isArray() && groupFields.isEmpty())
            || display == null || !template.equals(display.templateCode()) || !display.equals(displaySource(plan))) {
            throw invalid("处置样例、分组、确切 04 版本或已锁展示模板不匹配");
        }
    }

    private static String requireGainConfiguration(JsonNode config, PlatformAssetDisposalTrialFacts facts,
                                                   JsonNode registration) {
        boolean gain = facts.gainOrLoss().signum() > 0;
        if (!("TRIAL-" + text(registration, "code") + "-GAIN-LOSS").equals(text(config, "configurationCode"))
            || config.path("configurationVersionNo").intValue() != 1
            || !"ISOLATED_TRIAL_SAMPLE".equals(text(config, "scope"))
            || !text(registration, "standard").equals(text(config, "standard"))
            || !facts.method().equals(text(config, "disposalMethod"))
            || facts.date().getYear() != config.path("subjectYear").intValue()
            || !text(registration, "subjectVersionCode").equals(text(config, "subjectVersionCode"))
            || !(gain ? "GAIN" : "LOSS").equals(text(config, "netSign"))
            || !(gain ? "CREDIT" : "DEBIT").equals(text(config, "direction"))) {
            throw invalid("隔离损益配置与准则、方式、损益方向或确切版本不符");
        }
        return text(config, "subjectCode");
    }

    static void requireSubject(PlatformTrialSubjectSource subjects, String role, String code) {
        String category = switch (role) {
            case "PAYABLE" -> "负债";
            case "DISPOSAL_GAIN_LOSS" -> "损益";
            default -> "资产";
        };
        var leaf = subject(subjects, code);
        if (leaf == null || !category.equals(leaf.category())) {
            throw invalid("锁定的 04 目录无法唯一定位处置角色对应的启用末级科目");
        }
    }

    private static PlatformTrialSubject subject(PlatformTrialSubjectSource subjects, String code) {
        var matches = subjects.subjects().stream().filter(item -> code.equals(item.subjectCode())).toList();
        return matches.size() == 1 ? matches.getFirst() : null;
    }

    private record DisposalInput(Map<String, Object> header, Map<String, Object> line,
                                 List<Map<String, Object>> lines) implements Input {
        @Override public Object field(Field field) {
            return switch (field.scope()) {
                case HEADER -> header.get(field.code());
                case LINE -> line.get(field.code());
                case GROUP -> null;
            };
        }

        @Override public Iterable<?> collectionField(String collection, String field) {
            if (!"lines".equals(collection)) throw invalid("处置规则引用了未登记的明细集合");
            return lines.stream().map(line -> line.get(field)).toList();
        }
    }
}
