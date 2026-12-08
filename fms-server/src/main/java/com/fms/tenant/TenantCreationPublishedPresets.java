package com.fms.tenant;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.asset.AssetCategoryPresetService;
import com.fms.businessvoucher.FormalVoucherPresetService;
import com.fms.period.CarryForwardPresetService;
import com.fms.voucher.AccountingRuleProvisioner;
import com.fms.voucher.AccountingRulePresetSources.InitializationMember;
import com.fms.voucher.AccountingRulePresetSources.InitializationScenario;
import com.fms.voucher.AccountingRulePresetSources.InitializationSource;
import com.fms.voucher.VoucherSummaryLibraryService;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/** 创建预留中正式平台预置的身份、确切发布版本和正文摘要。 */
record TenantCreationPublishedPresets(int definitionVersion, Preset voucherSummary, Preset assetCategories,
    @JsonInclude(JsonInclude.Include.NON_NULL) List<Preset> carryForward,
    @JsonInclude(JsonInclude.Include.NON_NULL) List<Preset> businessVoucherTemplates,
    @JsonInclude(JsonInclude.Include.NON_NULL) List<AccountingRuleSource> accountingRules) {
    private static final ObjectMapper JSON = new ObjectMapper();

    TenantCreationPublishedPresets {
        if (definitionVersion <= 0 || voucherSummary == null || assetCategories == null) throw invalid();
        if (carryForward != null) {
            carryForward = List.copyOf(carryForward);
            if (carryForward.size() != 3 || carryForward.stream().map(Preset::presetId).distinct().count() != 3) throw invalid();
        }
        if (businessVoucherTemplates != null) {
            businessVoucherTemplates = List.copyOf(businessVoucherTemplates);
            if (businessVoucherTemplates.isEmpty()
                || businessVoucherTemplates.stream().map(Preset::presetId).distinct().count() != businessVoucherTemplates.size()
                || businessVoucherTemplates.stream().map(Preset::templateCode).distinct().count() != businessVoucherTemplates.size()) {
                throw invalid();
            }
        }
        if (accountingRules != null) accountingRules = List.copyOf(accountingRules);
    }

    static TenantCreationPublishedPresets from(TenantInitializationPackages.PublishedPresetSelection selection,
        VoucherSummaryLibraryService.Preset summaries, AssetCategoryPresetService.Preset categories,
        List<CarryForwardPresetService.AdoptionSource> carryForward, List<FormalVoucherPresetService.Preset> businessTemplates,
        List<InitializationSource> accountingRules) {
        if (!carryForward.stream().map(source -> source.preset().definition().ruleType()).toList().equals(List.of("income", "expense", "profit"))
            || carryForward.stream().anyMatch(source -> source.preset().definition().accountingStandard() != selection.accountingStandard())) {
            throw new TenantLifecycleFenceException("原初始化方案的结转规则类型或会计准则不一致");
        }
        if (accountingRules.stream().anyMatch(rule -> !businessTemplates.contains(rule.voucherTemplate()))) {
            throw new TenantLifecycleFenceException("会计规则引用的确切展示模板与初始化方案所选版本不一致");
        }
        AccountingRuleProvisioner.requireDistinctNames(accountingRules);
        var result = new TenantCreationPublishedPresets(selection.definitionVersion(),
            new Preset(summaries.templateCode(), summaries.presetId(), summaries.sourceVersionNo(),
                summaries.sourceRevision(), summaries.versionCode(), digest(summaries.definition()),
                summaries.definition().items().size()),
            assetCategoryPreset(categories),
            carryForward.stream().map(TenantCreationPublishedPresets::carryForwardPreset).toList(),
            businessTemplates.stream().map(TenantCreationPublishedPresets::businessVoucherPreset).toList(),
            accountingRules.stream().map(TenantCreationPublishedPresets::accountingRuleSource).toList());
        if (!result.matchesSelection(selection)) {
            throw new TenantLifecycleFenceException("实际发布预置与原初始化方案的组件编码不一致");
        }
        return result;
    }

    static Preset assetCategoryPreset(AssetCategoryPresetService.Preset categories) {
        return new Preset(categories.templateCode(), categories.presetId(), categories.sourceVersionNo(),
            categories.sourceRevision(), categories.versionCode(), digest(categories.definition()),
            categories.definition().categories().size());
    }

    private static Preset businessVoucherPreset(FormalVoucherPresetService.Preset template) {
        return new Preset(template.templateCode(), template.presetId(), template.sourceVersionNo(), template.sourceRevision(),
            template.versionCode(), digest(template.definition()), 1);
    }

    static Preset carryForwardPreset(CarryForwardPresetService.AdoptionSource source) {
        var preset = source.preset();
        var rule = source.ruleSource();
        var template = rule.voucherTemplate();
        if (!validDigest(rule.trialProofSha256())) throw invalid();
        // 08正文只存07规则引用。分别冻结下游版本、来源修订与正文，防止原08版本未动但依赖已变。
        var dependencies = new CarryForwardDependencies(rule.definition().path("eventTypeId").textValue(),
            rule.definition().path("typeVersionId").textValue(),
            new SourceVersion("ACCOUNTING_RULE_PRESET", rule.presetId(), rule.versionNo(),
                rule.sourceRevision(), digest(rule.definition())),
            rule.mappings().stream().map(mapping -> new SourceVersion(mapping.recordType(), mapping.presetId(),
                mapping.versionNo(), mapping.sourceRevision(), digest(mapping.definition()))).toList(),
            new SourceVersion("VOUCHER_MAPPING_PRESET", template.presetId(), template.sourceVersionNo(),
                template.sourceRevision(), digest(template.definition())), rule.trialProofSha256());
        return new Preset(preset.templateCode(), preset.presetId(), preset.sourceVersionNo(), preset.sourceRevision(),
            preset.versionCode(), digest(preset.definition()), 1, dependencies);
    }

    record CarryForwardDependencies(String eventTypeId, String typeVersionId, SourceVersion rule,
        List<SourceVersion> mappings, SourceVersion voucherTemplate,
        @JsonInclude(JsonInclude.Include.NON_NULL) String trialProofSha256) {
        CarryForwardDependencies {
            if (!positiveId(eventTypeId) || !positiveId(typeVersionId) || rule == null || voucherTemplate == null
                || mappings == null || mappings.isEmpty() || trialProofSha256 != null && !validDigest(trialProofSha256)) throw invalid();
            mappings = List.copyOf(mappings);
        }
    }

    record SourceVersion(String recordType, String presetId, String versionNo, String sourceRevision, String contentSha256) {
        SourceVersion {
            if (recordType == null || recordType.isBlank() || !positiveId(presetId) || !positiveId(versionNo)
                || !positiveId(sourceRevision) || !validDigest(contentSha256)) throw invalid();
        }
    }

    record AccountingRuleSource(InitializationScenario scenario, String ruleCode, String versionCode, SourceVersion rule,
        String eventTypeId, String typeVersionId, String trialProofSha256, List<AccountingMappingSource> mappings,
        Preset voucherTemplate) {
        AccountingRuleSource {
            if (scenario == null || ruleCode == null || ruleCode.isBlank() || versionCode == null || versionCode.isBlank()
                || rule == null || !"ACCOUNTING_RULE_PRESET".equals(rule.recordType()) || !positiveId(eventTypeId)
                || !positiveId(typeVersionId) || !validDigest(trialProofSha256) || mappings == null || mappings.isEmpty()
                || voucherTemplate == null || !scenario.name().equals(voucherTemplate.templateCode())) throw invalid();
            mappings = List.copyOf(mappings);
        }

        boolean matchesMember(InitializationMember member) {
            var subjectCodes = new HashSet<String>();
            var auxiliaryCodes = new HashSet<String>();
            for (var mapping : mappings) {
                var codes = "SUBJECT_MAPPING_PRESET".equals(mapping.source().recordType()) ? subjectCodes : auxiliaryCodes;
                if (!codes.add(mapping.code())) return false;
            }
            return scenario == member.scenario() && ruleCode.equals(member.ruleCode())
                && voucherTemplate.templateCode().equals(member.templateCode())
                && subjectCodes.equals(member.subjectMappingCodes()) && auxiliaryCodes.equals(member.auxiliaryMappingCodes());
        }
    }

    record AccountingMappingSource(String code, String versionCode, SourceVersion source) {
        AccountingMappingSource {
            if (code == null || code.isBlank() || versionCode == null || versionCode.isBlank() || source == null
                || !List.of("SUBJECT_MAPPING_PRESET", "AUX_MAPPING_PRESET").contains(source.recordType())) throw invalid();
        }
    }

    private static AccountingRuleSource accountingRuleSource(InitializationSource rule) {
        var definition = rule.definition();
        return new AccountingRuleSource(rule.member().scenario(), rule.member().ruleCode(), rule.versionCode(),
            new SourceVersion("ACCOUNTING_RULE_PRESET", rule.presetId(), rule.versionNo(), rule.sourceRevision(), rule.contentSha256()),
            definition.path("eventTypeId").textValue(), definition.path("typeVersionId").textValue(), rule.trialProofSha256(),
            rule.mappings().stream().map(mapping -> new AccountingMappingSource(mapping.templateCode(), mapping.versionCode(),
                new SourceVersion(mapping.recordType(), mapping.presetId(), mapping.versionNo(),
                    mapping.sourceRevision(), mapping.contentSha256()))).toList(), businessVoucherPreset(rule.voucherTemplate()));
    }

    boolean matchesSelection(TenantInitializationPackages.PublishedPresetSelection selection) {
        boolean sameComponents = definitionVersion == selection.definitionVersion()
            && voucherSummary.templateCode().equals(selection.voucherSummaryPreset())
            && assetCategories.templateCode().equals(selection.assetCategoryPreset())
            && carryForward != null && carryForward.stream().map(Preset::templateCode).toList().equals(selection.carryForwardPresets())
            && businessVoucherTemplates != null && businessVoucherTemplates.stream().map(Preset::templateCode).toList()
                .equals(selection.businessVoucherPresets().stream().map(TenantInitializationPackages.BusinessVoucherPreset::code).toList())
            && accountingRules != null && accountingRules.size() == selection.accountingRules().size();
        if (!sameComponents) return false;
        var members = selection.requireAccountingMembers();
        for (int i = 0; i < members.size(); i++) {
            if (!accountingRules.get(i).matchesMember(members.get(i))) return false;
        }
        return true;
    }

    String businessVoucherSourceVersion() {
        return "VOUCHER_MAPPING_PRESET:" + digest(businessVoucherTemplates);
    }

    String carryForwardSourceVersion() {
        return carryForwardSourceVersion(carryForward);
    }

    static String carryForwardSourceVersion(List<Preset> presets) {
        return "CARRY_FORWARD_RULES:" + digest(presets);
    }

    record Preset(String templateCode, String presetId, String versionNo, String sourceRevision, String versionCode,
        String contentSha256, int itemCount,
        @JsonInclude(JsonInclude.Include.NON_NULL) CarryForwardDependencies carryForwardDependencies) {
        Preset(String templateCode, String presetId, String versionNo, String sourceRevision, String versionCode,
            String contentSha256, int itemCount) {
            this(templateCode, presetId, versionNo, sourceRevision, versionCode, contentSha256, itemCount, null);
        }

        Preset {
            if (templateCode == null || templateCode.isBlank() || !positiveId(presetId) || !positiveId(versionNo) || !positiveId(sourceRevision)
                || versionCode == null || versionCode.isBlank() || !validDigest(contentSha256)
                || itemCount <= 0) throw invalid();
        }

        long presetKey() { return Long.parseLong(presetId); }
        long versionNumber() { return Long.parseLong(versionNo); }
        long revisionNumber() { return Long.parseLong(sourceRevision); }

        boolean matchesCopy(String actualId, String actualVersion, String actualRevision, List<String> ids) {
            return presetId.equals(actualId) && versionNo.equals(actualVersion)
                && sourceRevision.equals(actualRevision) && ids.size() == itemCount
                && ids.stream().allMatch(TenantCreationPublishedPresets::positiveId)
                && ids.stream().distinct().count() == itemCount;
        }

        String sourceVersion(String component) {
            return component + ":" + presetId + ":" + versionNo + ":" + sourceRevision + ":" + contentSha256;
        }

        Map<String, Object> result(String component, Object enterpriseIds) {
            return Map.of("source_version", sourceVersion(component), "template_code", templateCode,
                "preset_id", presetId, "version_code", versionCode, "source_version_no", versionNo,
                "source_revision", sourceRevision, "content_sha256", contentSha256, "enterprise_ids", enterpriseIds);
        }

    }

    private static boolean positiveId(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,18}")) return false;
        try { return Long.parseLong(value) > 0; }
        catch (NumberFormatException overflow) { return false; }
    }

    private static boolean validDigest(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }

    static String digest(Object body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(body)));
        } catch (NoSuchAlgorithmException | JsonProcessingException failure) {
            throw new IllegalStateException("初始化预置正文摘要生成失败", failure);
        }
    }

    private static TenantLifecycleFenceException invalid() {
        return new TenantLifecycleFenceException("初始化预置身份、版本或数量不可核实");
    }
}
