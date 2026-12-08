package com.fms.voucher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.auxiliary.AuxiliaryPresetVersionService;
import com.fms.common.exception.BusinessException;
import com.fms.subject.AccountingSubjectService;
import com.fms.subject.AccountingSubjectService.PlatformTrialSubjectSource;
import com.fms.tenant.AccountingStandard;
import com.fms.voucher.AccountingRulePresetPublication.Publication;
import com.fms.voucher.PlatformAccountingMappingDefinition.AuxiliaryTarget;
import com.fms.voucher.PlatformAccountingMappingDefinition.Mapping;
import com.fms.voucher.PlatformAccountingMappingDefinition.SubjectTarget;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 资产规则按冻结模型和分录来源试算，平台发布不开放企业事件受理。 */
@Service
class AccountingRuleAssetPostingPresetService {
    private final AccountingEventTypeCatalog events;
    private final AccountingRulePresetPublication publications;
    private final AccountingRulePresetSources sources;
    private final PlatformAssetPostingTrialSamples samples;
    private final PlatformAssetDisposalTrialSamples disposalSamples;
    private final PlatformAccountingMappingDefinition mappings;
    private final AccountingSubjectService subjects;
    private final AuxiliaryPresetVersionService auxiliaryTypes;

    AccountingRuleAssetPostingPresetService(AccountingEventTypeCatalog events, AccountingRulePresetPublication publications,
        AccountingRulePresetSources sources, PlatformAssetPostingTrialSamples samples,
        PlatformAssetDisposalTrialSamples disposalSamples, PlatformAccountingMappingDefinition mappings,
        AccountingSubjectService subjects, AuxiliaryPresetVersionService auxiliaryTypes) {
        this.events = events;
        this.publications = publications;
        this.sources = sources;
        this.samples = samples;
        this.disposalSamples = disposalSamples;
        this.mappings = mappings;
        this.subjects = subjects;
        this.auxiliaryTypes = auxiliaryTypes;
    }

    boolean handles(JsonNode definition) {
        String type = definition.path("eventTypeId").textValue();
        return events.isAssetPostingType(type) || events.isAssetDepreciationType(type) || events.isAssetDisposalType(type);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Publication publish(String templateCode, String requestKey, Long expectedRevision, String versionCode,
        JsonNode definition) {
        // 使用原发布事务及原键受理。只有首次提交才解释样例，历史回执仍按原已发布内容回读。
        return publications.publish(templateCode, requestKey, expectedRevision, versionCode, definition, this::trialProof);
    }

    private ObjectNode trialProof(JsonNode definition) {
        String type = definition.path("eventTypeId").textValue();
        AccountingStandard standard = switch (definition.path("compatibility").path("accountingStandard").asText("")) {
            case "enterprise" -> AccountingStandard.enterprise;
            case "small" -> AccountingStandard.small;
            default -> throw invalid("固定资产规则试算缺少实际会计准则");
        };
        if (events.isAssetDisposalType(type)) return disposalProof(definition, standard);
        boolean depreciation = events.isAssetDepreciationType(type);
        var registered = depreciation ? samples.requireDepreciation(standard) : samples.require(standard);
        var registration = registered.registration();
        var plan = depreciation
            ? sources.lockAssetDepreciationTrialPlan(definition, standard, events.requireAssetDepreciationTrialVersion())
            : sources.lockAssetPostingTrialPlan(definition, standard, events.requireAssetPostingTrialVersion());
        var parsedMappings = plan.mappings().stream()
            .map(mapping -> depreciation ? mappings.parseForAssetDepreciation(mapping.recordType(), mapping.definition())
                : mappings.parseForAssetPosting(mapping.recordType(), mapping.definition())).toList();
        var expectedScopes = depreciation
            ? Set.of(PlatformAssetDepreciationTrialEvaluator.EXPENSE_SCOPE, PlatformAssetDepreciationTrialEvaluator.ACCUMULATED_SCOPE)
            : Set.of("ASSET_CATEGORY_SUBJECT", "ASSET_CONFIRMED_COUNTERPART");
        var catalogs = lockCatalogs(standard, registration, parsedMappings, expectedScopes);
        var proof = AccountingRulePeriodPresetService.publicationProof(definition, standard, catalogs.subjects(),
            catalogs.auxiliaryVersion(), catalogs.dimensions(), plan);
        var results = proof.putArray("samples");
        for (var sample : registered.cases()) {
            var checked = depreciation
                ? PlatformAssetDepreciationTrialEvaluator.evaluate(sample, registration, plan,
                    parsedMappings, catalogs.subjects(), catalogs.dimensionCodes(), definition.path("grouping"))
                : PlatformAssetPostingTrialEvaluator.evaluate(sample, registration, plan,
                    parsedMappings, catalogs.subjects(), catalogs.dimensionCodes(), definition.path("grouping"));
            results.addObject().put("sampleCode", sample.code()).put("versionNo", Integer.toString(sample.versionNo()))
                .put("sampleSha256", sample.sha256()).set("result", checked);
        }
        return proof;
    }

    private ObjectNode disposalProof(JsonNode definition, AccountingStandard standard) {
        String method = definition.path("compatibility").path("disposalMethod").textValue();
        var plan = sources.lockAssetDisposalTrialPlan(definition, standard, method);
        var registered = disposalSamples.require(standard.name(), method);
        var registration = registered.registration();
        var parsedMappings = plan.mappings().stream()
            .map(mapping -> mappings.parseForAssetDisposal(mapping.recordType(), mapping.definition())).toList();
        var expectedScopes = new HashSet<String>();
        registration.path("isolatedSubjectsByRole").fieldNames()
            .forEachRemaining(role -> expectedScopes.add("ASSET_DISPOSAL_" + role));
        var catalogs = lockCatalogs(standard, registration, parsedMappings, expectedScopes);
        var display = PlatformAssetDisposalTrialEvaluator.displaySource(plan);
        var proof = AccountingRulePeriodPresetService.publicationProof(definition, standard, catalogs.subjects(),
            catalogs.auxiliaryVersion(), catalogs.dimensions(), plan);
        // 展示稳定码和正文摘要随原版本留存，回读才能区分出售与报废的实际展示依据。
        ((ObjectNode) proof.path("dependencies").path("template")).put("templateCode", display.templateCode())
            .put("configurationSha256", display.configurationSha256());
        ((ObjectNode) proof.path("dependencies")).set("disposalGainLoss",
            PlatformAssetDisposalTrialEvaluator.requirePublishedGainLoss(plan, parsedMappings, catalogs.subjects(), method));
        var results = proof.putArray("samples");
        for (var sample : registered.cases()) {
            var checked = PlatformAssetDisposalTrialEvaluator.evaluate(sample, registration, plan, parsedMappings,
                catalogs.subjects(), catalogs.dimensionCodes(), definition.path("grouping"), display);
            results.addObject().put("sampleCode", sample.code()).put("versionNo", Integer.toString(sample.versionNo()))
                .put("sampleSha256", sample.sha256())
                .put("resultSha256", AccountingRulePresetSources.trialDefinitionDigest(checked)).set("result", checked);
        }
        return proof;
    }

    private TrialCatalogs lockCatalogs(AccountingStandard standard, JsonNode registration,
                                       List<Mapping> parsedMappings, Set<String> expectedScopes) {
        int year = registration.path("subjectYear").intValue();
        String subjectVersion = registration.path("subjectVersionCode").textValue();
        var subjectSource = subjects.readForPlatformRuleTrial(standard, year, subjectVersion);
        var scopeKinds = new HashSet<String>();
        var dimensionCodes = new HashSet<String>();
        String auxiliaryVersion = null;
        for (var mapping : parsedMappings) {
            switch (mapping.target()) {
                case SubjectTarget target -> {
                    if (target.subjectYear() != year || !subjectVersion.equals(target.subjectVersionCode())) {
                        throw invalid("固定资产科目映射须关联登记样例所用的确切04公共版");
                    }
                    scopeKinds.add(target.sourceScopeKind());
                }
                case AuxiliaryTarget target -> {
                    if (auxiliaryVersion != null && !auxiliaryVersion.equals(target.auxiliaryVersionNo())) {
                        throw invalid("固定资产试算的辅助映射须关联同一05公共版");
                    }
                    auxiliaryVersion = target.auxiliaryVersionNo();
                    dimensionCodes.add(target.dimensionCode());
                    dimensionCodes.add(target.sourceDimensionCode());
                }
            }
        }
        if (expectedScopes.isEmpty() || !scopeKinds.equals(expectedScopes) || auxiliaryVersion == null) {
            throw invalid("固定资产试算缺少合法科目或辅助映射");
        }
        var dimensions = auxiliaryTypes.readForPlatformRuleTrial(auxiliaryVersion).items().stream()
            .filter(item -> dimensionCodes.contains(item.dimCode())).toList();
        if (dimensions.size() != dimensionCodes.size()) throw invalid("05公共版本无法定位规则所用的全部辅助类型");

        return new TrialCatalogs(subjectSource, auxiliaryVersion, dimensions, dimensionCodes);
    }

    private record TrialCatalogs(PlatformTrialSubjectSource subjects, String auxiliaryVersion,
                                 List<AuxiliaryPresetVersionService.Item> dimensions, Set<String> dimensionCodes) { }

    private static BusinessException invalid(String message) {
        return new BusinessException(52033, message, HttpStatus.CONFLICT);
    }
}
