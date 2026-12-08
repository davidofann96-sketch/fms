package com.fms.tenant;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.businessvoucher.FormalVoucherPresetService;
import com.fms.common.exception.BusinessException;
import com.fms.voucher.AccountingRulePresetSources.InitializationMember;
import com.fms.voucher.AccountingRulePresetSources.InitializationScenario;
import java.io.IOException;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;

/** 模块01随程序发布的初始化方案。方案身份和业务组件的实际发布版本分别维护。 */
public final class TenantInitializationPackages {
    private static final String RESOURCE = "/tenant/initialization-packages-v1.json";
    private static final Optional<Catalog> PUBLISHED = readCatalog();

    private TenantInitializationPackages() { }

    public record Option(String packageId, String displayName) { }

    record PublishedPresetSelection(int definitionVersion, String voucherSummaryPreset, String assetCategoryPreset,
        AccountingStandard accountingStandard, List<String> carryForwardPresets, List<String> reportPresets,
        List<BusinessVoucherPreset> businessVoucherPresets, List<RulePreset> accountingRules,
        Map<String, RuleMappings> accountingRuleMappings) {
        List<InitializationMember> requireAccountingMembers() {
            return accountingRules.stream().map(rule -> {
                var mappings = accountingRuleMappings.get(rule.code());
                if (mappings == null) {
                    throw new BusinessException(1092, "初始化方案缺少已登记的规则映射清单：" + rule.code(), HttpStatus.CONFLICT);
                }
                return new InitializationMember(rule.scenario(), rule.code(), rule.scenario().name(),
                    Set.copyOf(mappings.subjectMappingCodes()), Set.copyOf(mappings.auxiliaryMappingCodes()));
            }).toList();
        }
    }

    record RulePreset(InitializationScenario scenario, String code) { }

    private record RuleMappings(List<String> subjectMappingCodes, List<String> auxiliaryMappingCodes) {
        boolean complete() {
            return !subjectMappingCodes.isEmpty() && validCodes(subjectMappingCodes) && validCodes(auxiliaryMappingCodes);
        }

        private static boolean validCodes(List<String> codes) {
            return codes.stream().allMatch(code -> code != null && !code.isBlank())
                && new HashSet<>(codes).size() == codes.size();
        }
    }

    record BusinessVoucherPreset(String code, String businessModule, String businessType, String voucherTypeCode) {
        void requireSource(FormalVoucherPresetService.Preset source) {
            var body = source.definition();
            if (!code.equals(source.templateCode()) || !businessModule.equals(body.businessModule())
                || !businessType.equals(body.businessType()) || !voucherTypeCode.equals(body.voucherTypeCode())) {
                throw new BusinessException(1092, "业务凭证展示模板与初始化方案用途不一致：" + code, HttpStatus.CONFLICT);
            }
        }
    }

    private record Definition(String packageId, String displayName, AccountingStandard accountingStandard,
            boolean enabled, List<String> carryForwardPresets, List<String> reportPresets, List<RulePreset> accountingRules) { }

    private record Catalog(int definitionVersion, String voucherSummaryPreset, String assetCategoryPreset,
            List<Definition> packages, List<BusinessVoucherPreset> businessVoucherPresets,
            Map<String, RuleMappings> accountingRuleMappings) { }

    static List<Option> options(AccountingStandard standard, InitializationMode mode, Integer fiscalYear) {
        if (standard == null || mode == null || (mode == InitializationMode.auto && fiscalYear == null)
                || (fiscalYear != null && (fiscalYear < 1 || fiscalYear > 9999))) {
            throw new BusinessException(4001, "初始化方案查询参数无效", HttpStatus.BAD_REQUEST);
        }
        var catalog = catalog();
        return catalog.packages().stream()
            .filter(definition -> definition.accountingStandard() == standard && definition.enabled() && registered(catalog, definition, mode))
            .map(definition -> new Option(definition.packageId(), definition.displayName()))
            .sorted(Comparator.comparing(Option::packageId)).toList();
    }

    static void requireSelected(TenantCreateRequest request) {
        var catalog = catalog();
        var definition = requireDefinition(catalog, request);
        if (!registered(catalog, definition, request.initializationMode())) {
            throw new BusinessException(1092, definition.packageId() + " 尚未登记完整的正式会计规则及映射成员",
                HttpStatus.CONFLICT);
        }
    }

    static PublishedPresetSelection publishedPresetSelection(TenantCreateRequest request) {
        return publishedPresetSelection(request.accountingStandard(), request.initializationPackage());
    }

    static PublishedPresetSelection publishedPresetSelection(AccountingStandard standard, String packageId) {
        var catalog = catalog();
        var definition = requireDefinition(catalog, standard, packageId);
        return new PublishedPresetSelection(catalog.definitionVersion(), catalog.voucherSummaryPreset(),
            catalog.assetCategoryPreset(), definition.accountingStandard(), List.copyOf(definition.carryForwardPresets()),
            List.copyOf(definition.reportPresets()), List.copyOf(catalog.businessVoucherPresets()),
            List.copyOf(definition.accountingRules()), Map.copyOf(catalog.accountingRuleMappings()));
    }

    private static Definition requireDefinition(Catalog catalog, TenantCreateRequest request) {
        return requireDefinition(catalog, request.accountingStandard(), request.initializationPackage());
    }

    private static Definition requireDefinition(Catalog catalog, AccountingStandard standard, String packageId) {
        return catalog.packages().stream().filter(definition -> definition.enabled()
            && definition.accountingStandard() == standard
            && definition.packageId().equals(packageId)).findFirst()
            .orElseThrow(() -> new BusinessException(4001, "所选初始化方案无效、已停用或与会计准则不符，请重新选择",
                HttpStatus.BAD_REQUEST));
    }

    private static boolean registered(Catalog catalog, Definition definition, InitializationMode mode) {
        return mode == InitializationMode.skip || mode == InitializationMode.auto
            && definition.accountingRules().stream().allMatch(rule -> catalog.accountingRuleMappings().containsKey(rule.code()));
    }

    private static Catalog catalog() {
        return PUBLISHED.orElseThrow(() -> new TenantLifecycleFenceException("初始化方案发布资料无法核实"));
    }

    private static Optional<Catalog> readCatalog() {
        var json = new ObjectMapper(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS,
                DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);
        try (var input = TenantInitializationPackages.class.getResourceAsStream(RESOURCE)) {
            if (input == null) return Optional.empty();
            var catalog = json.readValue(input, Catalog.class);
            if (catalog.definitionVersion() != 2 || catalog.voucherSummaryPreset().isBlank()
                || catalog.assetCategoryPreset().isBlank() || !hasBusinessVoucherPresets(catalog.businessVoucherPresets())) {
                return Optional.empty();
            }
            var ids = new HashSet<String>();
            var standards = new HashSet<AccountingStandard>();
            var ruleCodes = new HashSet<String>();
            for (var definition : catalog.packages()) {
                if (definition == null || definition.packageId().isBlank() || definition.displayName().isBlank()
                    || !ids.add(definition.packageId()) || !standards.add(definition.accountingStandard())
                    || !hasThreePresets(definition.carryForwardPresets()) || !hasThreePresets(definition.reportPresets())
                    || !hasAccountingRules(definition.accountingRules(), ruleCodes)) {
                    return Optional.empty();
                }
            }
            if (!standards.equals(Set.of(AccountingStandard.small, AccountingStandard.enterprise))
                || !ruleCodes.containsAll(catalog.accountingRuleMappings().keySet())
                || catalog.accountingRuleMappings().values().stream().anyMatch(value -> value == null || !value.complete())) {
                return Optional.empty();
            }
            return Optional.of(catalog);
        } catch (IOException | RuntimeException invalidSource) {
            return Optional.empty();
        }
    }

    private static boolean hasBusinessVoucherPresets(List<BusinessVoucherPreset> presets) {
        var required = new HashSet<>(Set.of("EXTERNAL_STANDARD", "EXTERNAL_GENERIC"));
        for (var scenario : InitializationScenario.values()) required.add(scenario.name());
        for (var preset : presets) {
            if (preset == null || !required.remove(preset.code()) || preset.businessModule().isBlank()
                || preset.businessType().isBlank() || !Set.of("GL", "REC", "PAY", "TRF").contains(preset.voucherTypeCode())) return false;
        }
        return required.isEmpty();
    }

    private static boolean hasAccountingRules(List<RulePreset> rules, Set<String> assignedCodes) {
        var required = EnumSet.allOf(InitializationScenario.class);
        for (var rule : rules) {
            if (rule == null || !required.remove(rule.scenario()) || rule.code().isBlank() || !assignedCodes.add(rule.code())) return false;
        }
        return required.isEmpty();
    }

    private static boolean hasThreePresets(List<String> codes) {
        return codes.size() == 3 && codes.stream().allMatch(code -> code != null && !code.isBlank())
            && new HashSet<>(codes).size() == codes.size();
    }
}
