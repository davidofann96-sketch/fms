package com.fms.voucher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.auxiliary.AuxiliaryPresetVersionService;
import com.fms.common.exception.BusinessException;
import com.fms.subject.AccountingSubjectService;
import com.fms.subject.AccountingSubjectService.PlatformTrialSubjectSource;
import com.fms.tenant.AccountingStandard;
import com.fms.voucher.PlatformAccountingMappingDefinition.AuxiliaryTarget;
import com.fms.voucher.PlatformAccountingMappingDefinition.Mapping;
import com.fms.voucher.PlatformAccountingMappingDefinition.SubjectTarget;
import com.fms.voucher.PlatformFundTrialSamples.Binding;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** 供原平台发布事务进行资金专属依赖锁读和试算，不写入发布结果。 */
@Service
final class PlatformFundTrialProofService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> CASH_BANK_ROOTS = Set.of("1001", "1002");
    private final AccountingEventTypeCatalog events;
    private final AccountingRulePresetSources sources;
    private final PlatformAccountingMappingDefinition mappingDefinitions;
    private final AccountingSubjectService subjects;
    private final AuxiliaryPresetVersionService auxiliaryTypes;
    private final PlatformFundTrialSamples samples;

    PlatformFundTrialProofService(AccountingEventTypeCatalog events, AccountingRulePresetSources sources,
                                 PlatformAccountingMappingDefinition mappingDefinitions, AccountingSubjectService subjects,
                                 AuxiliaryPresetVersionService auxiliaryTypes, PlatformFundTrialSamples samples) {
        this.events = events;
        this.sources = sources;
        this.mappingDefinitions = mappingDefinitions;
        this.subjects = subjects;
        this.auxiliaryTypes = auxiliaryTypes;
        this.samples = samples;
    }

    boolean handles(JsonNode definition) {
        return events.fundTrialAction(definition.path("eventTypeId").textValue()) != null;
    }

    ObjectNode trialProof(JsonNode definition) {
        var action = events.fundTrialAction(definition.path("eventTypeId").textValue());
        var event = events.requireFundTrialVersion(action);
        var eventVersion = event.versions().getFirst();
        var compatibility = definition.path("compatibility");
        AccountingStandard standard = switch (compatibility.path("accountingStandard").asText("")) {
            case "enterprise" -> AccountingStandard.enterprise;
            case "small" -> AccountingStandard.small;
            default -> throw invalid("平台资金规则未选择实际会计准则");
        };
        String auxiliaryVersion = compatibility.path("auxiliaryVersionNo").textValue();
        if (auxiliaryVersion == null || !auxiliaryVersion.matches("[1-9][0-9]{0,18}")) {
            throw invalid("平台资金规则须选择确切已发布的05公共正版本");
        }
        var plan = sources.lockFundTrialPlan(definition, standard, action, event);
        List<Mapping> mappings = plan.mappings().stream().map(mapping -> mappingDefinitions.parseForFundTrial(
            mapping.recordType(), mapping.definition(), action)).toList();
        var subjectBindings = mappings.stream().map(Mapping::target).filter(SubjectTarget.class::isInstance)
            .map(SubjectTarget.class::cast).toList();
        var scopes = PlatformFundTrialFacts.scopeByRole(action);
        var mappedScopes = subjectBindings.stream().map(SubjectTarget::sourceScopeKind).collect(Collectors.toSet());
        if (!mappedScopes.equals(Set.copyOf(scopes.values()))) {
            throw invalid("资金试算未取得按场景冻结的两方科目来源");
        }
        var first = subjectBindings.getFirst();
        int subjectYear = first.subjectYear();
        String subjectVersion = first.subjectVersionCode();
        if (subjectBindings.stream().anyMatch(target -> target.subjectYear() != subjectYear
            || !subjectVersion.equals(target.subjectVersionCode()))) {
            throw invalid("资金两方映射须绑定同一04年度科目版本");
        }
        var subjectSource = subjects.readForPlatformRuleTrial(standard, subjectYear, subjectVersion);
        var dimensionCodes = new HashSet<String>();
        for (var mapping : mappings) {
            if (mapping.target() instanceof AuxiliaryTarget target) {
                if (!auxiliaryVersion.equals(target.auxiliaryVersionNo())) {
                    throw invalid("资金辅助映射须绑定规则选择的同一05公共版");
                }
                dimensionCodes.add(target.dimensionCode());
                dimensionCodes.add(target.sourceDimensionCode());
            }
        }
        // 两方均有据无需辅助的转账仍须锁定实际05发布版。
        var dimensions = auxiliaryTypes.readForPlatformRuleTrial(auxiliaryVersion).items().stream()
            .filter(item -> dimensionCodes.contains(item.dimCode())).toList();
        if (dimensions.size() != dimensionCodes.size()) throw invalid("05版本缺少资金规则所用辅助类型");
        var binding = new Binding(event.eventTypeId(), eventVersion.typeVersionId(), eventVersion.versionNo(), auxiliaryVersion);
        var registered = samples.require(standard, action, binding);
        var template = AccountingRulePresetSources.fundTemplate(action);
        var model = new PlatformFundTrialEvaluator.Model(action, binding, template.code(), template.voucherTypeCode(), scopes,
            cashBankLeaves(subjectSource));
        var results = JSON.createArrayNode();
        var actualTypes = new HashSet<String>();
        for (var sample : registered) {
            var result = PlatformFundTrialEvaluator.evaluate(sample, model, plan, mappings, subjectSource, dimensionCodes,
                definition.path("grouping"), actualTypes);
            results.addObject().put("sampleCode", sample.code()).put("versionNo", Integer.toString(sample.versionNo()))
                .put("sampleSha256", sample.sha256())
                .put("resultSha256", AccountingRulePresetSources.trialDefinitionDigest(result)).set("result", result);
        }
        var proof = AccountingRulePeriodPresetService.publicationProof(definition, standard, subjectSource,
            auxiliaryVersion, dimensions.stream().filter(item -> actualTypes.contains(item.dimCode())).toList(), plan);
        var dependencies = (ObjectNode) proof.get("dependencies");
        dependencies.put("auxiliaryVersionNo", auxiliaryVersion);
        // 回读按实际展示版身份和正文核试算，原凭证仅关联的场景同样保留该依据。
        ((ObjectNode) dependencies.get("template")).put("templateCode", plan.template().templateCode())
            .put("configurationSha256", AccountingRulePresetSources.trialDefinitionDigest(plan.template().definition().toJson(JSON)));
        return proof.set("samples", results);
    }

    static Set<String> cashBankLeaves(PlatformTrialSubjectSource source) {
        return source.subjects().stream().filter(subject -> "资产".equals(subject.category())
            && underCashBankRoot(subject.subjectCode(), source.parentBySubjectCode()))
            .map(AccountingSubjectService.PlatformTrialSubject::subjectCode).collect(Collectors.toUnmodifiableSet());
    }

    private static boolean underCashBankRoot(String code, Map<String, String> parents) {
        var visited = new HashSet<String>();
        for (String node = code; node != null && !node.isEmpty() && visited.add(node); node = parents.get(node)) {
            if (CASH_BANK_ROOTS.contains(node) && "".equals(parents.get(node))) return true;
        }
        return false;
    }

    private static BusinessException invalid(String reason) {
        return new BusinessException(52033, reason, HttpStatus.CONFLICT);
    }
}
