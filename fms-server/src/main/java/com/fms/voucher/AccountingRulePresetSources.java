package com.fms.voucher;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.businessvoucher.FormalVoucherPresetService;
import com.fms.auxiliary.AuxiliaryPresetVersionService;
import com.fms.common.exception.BusinessException;
import com.fms.subject.SubjectInitializationPlan;
import com.fms.tenant.AccountingStandard;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.voucher.AccountingRuleExpression.Field;
import com.fms.voucher.AccountingRuleExpression.Schema;
import com.fms.voucher.AccountingRuleExpression.Scope;
import com.fms.voucher.AccountingRuleExpression.Type;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 07 确切平台规则来源，供原发布、08结转和01自动建账事务使用。 */
@Service
public class AccountingRulePresetSources {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final DataSource primary;
    private final SqlSessionTemplate sessions;
    private final AccountingEventTypeCatalog catalog;
    private final FormalVoucherPresetService voucherTemplates;
    private final PlatformRuleTrialSamples trialSamples;
    private final PlatformAssetPostingTrialSamples assetSamples;
    private final PlatformFundTrialSamples fundSamples;

    public AccountingRulePresetSources(DataSource primary, SqlSessionTemplate sessions,
        AccountingEventTypeCatalog catalog, FormalVoucherPresetService voucherTemplates, PlatformRuleTrialSamples trialSamples,
        PlatformAssetPostingTrialSamples assetSamples, PlatformFundTrialSamples fundSamples) {
        this.primary = primary;
        this.sessions = sessions;
        this.catalog = catalog;
        this.voucherTemplates = voucherTemplates;
        this.trialSamples = trialSamples;
        this.assetSamples = assetSamples;
        this.fundSamples = fundSamples;
    }

    private enum RecordType { ACCOUNTING_RULE_PRESET, SUBJECT_MAPPING_PRESET, AUX_MAPPING_PRESET }

    private record Reference(RecordType type, long presetId, long versionNo) { }
    private record Published(String templateCode, String versionCode, long sourceRevision, JsonNode definition, JsonNode trialProof) { }

    public record CarryForwardBinding(AccountingStandard standard, String ruleType, String sourceAccount,
                                      String targetAccount, String direction) { }

    public record MappingSource(String recordType, String presetId, String versionNo, String sourceRevision,
                                String templateCode, String versionCode, JsonNode definition) {
        public String contentSha256() {
            return trialDefinitionDigest(definition);
        }
    }

    /** 全部为平台来源，不用平台ID作企业正式模板、映射或规则的身份。 */
    public record CarryForwardSource(String presetId, String versionNo, String sourceRevision,
                                     JsonNode definition, String trialProofSha256, List<MappingSource> mappings,
                                     FormalVoucherPresetService.Preset voucherTemplate, JsonNode trialDependencies) {
        public void requireCreationCatalogs(AccountingStandard standard, SubjectInitializationPlan subjects,
            AuxiliaryPresetVersionService.Version auxiliary) {
            requireInitializationCatalogs(subjects, auxiliary, standard, trialDependencies);
        }
    }

    public enum InitializationScenario {
        ASSET_POSTING, ASSET_DEPRECIATION, ASSET_SALE, ASSET_SCRAP, FUND_RECEIPT, FUND_PAYMENT, FUND_TRANSFER
    }

    /** 成员身份取自01发布的方案定义，引用集须与该规则已发布的确切依赖完全相同。 */
    public record InitializationMember(InitializationScenario scenario, String ruleCode, String templateCode,
                                       Set<String> subjectMappingCodes, Set<String> auxiliaryMappingCodes) {
        public InitializationMember {
            subjectMappingCodes = Set.copyOf(subjectMappingCodes);
            auxiliaryMappingCodes = Set.copyOf(auxiliaryMappingCodes);
        }
    }

    public record InitializationSource(InitializationMember member, String presetId, String versionNo, String versionCode,
                                       String sourceRevision, JsonNode definition, String trialProofSha256,
                                       List<MappingSource> mappings, FormalVoucherPresetService.Preset voucherTemplate) {
        public String contentSha256() {
            return trialDefinitionDigest(definition);
        }
    }

    void requirePublishedRuleName(JsonNode definition) {
        String event = definition.path("eventTypeId").textValue();
        if (event != null && (catalog.isAssetPostingType(event)
            || catalog.isAssetDepreciationType(event)
            || catalog.isAssetDisposalType(event)
            || catalog.fundTrialAction(event) != null)) {
            AccountingRuleProvisioner.nameKey(definition.path("ruleName").textValue());
        }
    }

    /** 首次受理按方案固定编码锁定当前可采用版，核验后才可把该版写入预留。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public InitializationSource lockCurrentForInitialization(InitializationMember member, AccountingStandard standard,
        SubjectInitializationPlan subjects, AuxiliaryPresetVersionService.Version auxiliary) {
        var mapper = mapper();
        if (member == null || member.ruleCode() == null || member.ruleCode().isBlank()) {
            throw conflict("初始化方案缺少07会计规则成员");
        }
        var pointer = mapper.lockCurrentRule(member.ruleCode().getBytes(StandardCharsets.UTF_8));
        if (pointer == null || pointer.presetId() == null || pointer.presetId() <= 0
            || !positiveDecimalId(JSON.getNodeFactory().textNode(pointer.currentVersionNo()))) {
            throw conflict("所选准则缺少已发布的07会计规则：" + member.ruleCode());
        }
        return readForInitialization(mapper, member, standard, subjects, auxiliary, pointer.presetId(),
            Long.parseLong(pointer.currentVersionNo()));
    }

    /** 最终事务只读原预留所指主档和版本，现有资格或依赖漂移时不得另选。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public InitializationSource lockExactForInitialization(InitializationMember member, AccountingStandard standard,
        SubjectInitializationPlan subjects, AuxiliaryPresetVersionService.Version auxiliary, long presetId, long versionNo) {
        return readForInitialization(mapper(), member, standard, subjects, auxiliary, presetId, versionNo);
    }

    private InitializationSource readForInitialization(AccountingRulePresetSourceMapper mapper, InitializationMember member,
        AccountingStandard standard, SubjectInitializationPlan subjects, AuxiliaryPresetVersionService.Version auxiliary,
        long presetId, long versionNo) {
        if (member == null || member.scenario() == null || standard == null || subjects == null || auxiliary == null
            || presetId <= 0 || versionNo <= 0 || member.subjectMappingCodes().isEmpty()) {
            throw conflict("初始化方案的07规则、科目映射或适用版本不完整");
        }
        var rule = lockPublished(mapper, new Reference(RecordType.ACCOUNTING_RULE_PRESET, presetId, versionNo));
        var definition = rule.definition();
        if (!rule.templateCode().equals(member.ruleCode())
            || !standard.name().equals(definition.path("compatibility").path("accountingStandard").textValue())) {
            throw conflict("初始化方案的07规则编码或准则与所选发布版不一致");
        }
        try { AccountingRuleProvisioner.nameKey(definition.path("ruleName").textValue()); }
        catch (TenantLifecycleFenceException invalidName) { throw conflict(invalidName.getMessage()); }
        var resolved = resolveInitializationMember(member.scenario(), definition, standard);
        var range = resolved.plan();
        if (range.validFrom().isAfter(LocalDate.of(subjects.year(), 12, 31))
            || range.validTo() != null && range.validTo().isBefore(LocalDate.of(subjects.year(), 1, 1))) {
            throw conflict("07规则发布版不适用于所选财政年度：" + member.ruleCode());
        }
        var dependencies = rule.trialProof().path("dependencies");
        requireInitializationCatalogs(subjects, auxiliary, standard, dependencies);
        requireInitializationDependencies(member, resolved, dependencies, auxiliary.version());
        if (catalog.isAssetDisposalType(definition.path("eventTypeId").textValue())) {
            requireInitializationDisposalGainLoss(definition, resolved, dependencies);
        }
        return new InitializationSource(member, Long.toString(presetId), Long.toString(versionNo), rule.versionCode(),
            Long.toString(rule.sourceRevision()), definition, trialDefinitionDigest(rule.trialProof()),
            resolved.mappings(), resolved.template());
    }

    private Resolved resolveInitializationMember(InitializationScenario scenario, JsonNode definition, AccountingStandard standard) {
        return switch (scenario) {
            case ASSET_POSTING -> lockAssetPostingTrialPlan(definition, standard, catalog.requireAssetPostingTrialVersion());
            case ASSET_DEPRECIATION -> lockAssetDepreciationTrialPlan(definition, standard, catalog.requireAssetDepreciationTrialVersion());
            case ASSET_SALE -> lockAssetDisposalTrialPlan(definition, standard, "出售");
            case ASSET_SCRAP -> lockAssetDisposalTrialPlan(definition, standard, "报废");
            case FUND_RECEIPT, FUND_PAYMENT, FUND_TRANSFER -> {
                var action = switch (scenario) {
                    case FUND_RECEIPT -> PlatformFundTrialFacts.Action.RECEIPT;
                    case FUND_PAYMENT -> PlatformFundTrialFacts.Action.PAYMENT;
                    case FUND_TRANSFER -> PlatformFundTrialFacts.Action.TRANSFER;
                    default -> throw new IllegalStateException("不属于资金初始化场景");
                };
                yield lockFundTrialPlan(definition, standard, action, catalog.requireFundTrialVersion(action));
            }
        };
    }

    private static void requireInitializationCatalogs(SubjectInitializationPlan subjects, AuxiliaryPresetVersionService.Version auxiliary,
        AccountingStandard standard, JsonNode dependencies) {
        var subjectProof = dependencies.path("subjects").path(0);
        var auxiliaryVersion = dependencies.path("auxiliaryVersionNo");
        if (dependencies.path("subjects").size() != 1 || subjectProof.path("year").intValue() != subjects.year()
            || !standard.name().equals(subjectProof.path("accountingStandard").textValue())
            || !subjects.versionCode().equals(subjectProof.path("versionCode").textValue())
            || !subjects.sourceRevision().equals(subjectProof.path("sourceRevision").textValue())
            || !auxiliaryVersion.isMissingNode() && !auxiliary.version().equals(auxiliaryVersion.textValue())) {
            throw conflict("07发布试算依据与本次冻结的04科目或05辅助类型版本不一致");
        }
        var dimensionCodes = auxiliary.items().stream().map(AuxiliaryPresetVersionService.Item::dimCode)
            .collect(java.util.stream.Collectors.toSet());
        for (var type : dependencies.path("auxiliaryTypes")) {
            if (!auxiliary.version().equals(type.path("versionNo").textValue())
                || !dimensionCodes.contains(type.path("dimCode").textValue())) {
                throw conflict("07规则采用所需辅助类型无法在本次冻结的05公共版定位");
            }
        }
    }

    private static void requireInitializationDependencies(InitializationMember member, Resolved resolved, JsonNode dependencies,
        String auxiliaryVersion) {
        if (!resolved.template().templateCode().equals(member.templateCode())) {
            throw conflict("07初始化展示模板已变化或与方案的确切成员不一致");
        }
        requireTrialDependencyVersions(resolved, dependencies);
        var subjectCodes = new HashSet<String>();
        var auxiliaryCodes = new HashSet<String>();
        for (var mapping : resolved.mappings()) {
            boolean auxiliary = "AUX_MAPPING_PRESET".equals(mapping.recordType());
            var codes = auxiliary ? auxiliaryCodes : subjectCodes;
            if (!codes.add(mapping.templateCode())
                || auxiliary && !auxiliaryVersion.equals(mapping.definition().path("target").path("auxiliaryVersionNo").textValue())) {
                throw conflict("07初始化科目或辅助映射的版本已变化：" + mapping.templateCode());
            }
        }
        if (!member.subjectMappingCodes().equals(subjectCodes) || !member.auxiliaryMappingCodes().equals(auxiliaryCodes)
            || auxiliaryCodes.isEmpty() && (!dependencies.path("auxiliaryTypes").isEmpty()
                || resolved.plan().entries().values().stream().anyMatch(entry -> !entry.auxiliaryRoles().isEmpty()))) {
            throw conflict("07平台规则的科目／辅助映射不足或与方案成员不一致");
        }
    }

    private static void requireTrialDependencyVersions(Resolved resolved, JsonNode dependencies) {
        var template = resolved.template();
        var templateProof = dependencies.path("template");
        if (!template.presetId().equals(templateProof.path("presetId").textValue())
            || !template.sourceVersionNo().equals(templateProof.path("versionNo").textValue())
            || !template.sourceRevision().equals(templateProof.path("sourceRevision").textValue())
            || templateProof.has("configurationSha256")
                && !trialDefinitionDigest(template.definition().toJson(JSON)).equals(templateProof.path("configurationSha256").textValue())) {
            throw conflict("07展示模板与原发布试算的确切来源或修订不一致");
        }
        // 发布证明已核引用集合，此处再核每项试算修订与当前锁定版的来源一致。
        var proofsByReference = new HashMap<List<String>, JsonNode>();
        dependencies.path("mappings").forEach(proof -> proofsByReference.put(mappingKey(proof), proof));
        for (var mapping : resolved.mappings()) {
            var proof = proofsByReference.get(List.of(mapping.recordType(), mapping.presetId(), mapping.versionNo()));
            if (proof == null || !mapping.sourceRevision().equals(proof.path("sourceRevision").textValue())) {
                throw conflict("07映射与原发布试算的确切修订不一致：" + mapping.templateCode());
            }
        }
    }

    private static void requireInitializationDisposalGainLoss(JsonNode definition, Resolved resolved, JsonNode dependencies) {
        var evidence = dependencies.path("disposalGainLoss");
        var sources = resolved.mappings().stream().filter(mapping -> "SUBJECT_MAPPING_PRESET".equals(mapping.recordType())
            && PlatformAccountingMappingDefinition.DISPOSAL_GAIN_LOSS_SCOPE.equals(
                mapping.definition().path("target").path("sourceScope").path("kind").textValue())).toList();
        if (!matchesDisposalGainLossProof(definition, dependencies) || sources.size() != 1) {
            throw conflict("处置规则缺少确切已发布的收益、损失科目依据");
        }
        var source = sources.getFirst();
        var target = source.definition().path("target");
        var scope = target.path("sourceScope");
        if (!source.presetId().equals(evidence.path("presetId").textValue())
            || !source.versionNo().equals(evidence.path("versionNo").textValue())
            || !source.sourceRevision().equals(evidence.path("sourceRevision").textValue())
            || !source.templateCode().equals(evidence.path("mappingCode").textValue())
            || !source.contentSha256().equals(evidence.path("configurationSha256").textValue())
            || !target.path("subjectYear").equals(evidence.path("subjectYear"))
            || !target.path("subjectVersionCode").equals(evidence.path("subjectVersionCode"))
            || !scope.path("gainSubjectCode").equals(evidence.path("gainSubjectCode"))
            || !scope.path("lossSubjectCode").equals(evidence.path("lossSubjectCode"))) {
            throw conflict("出售或报废的已锁损益映射与原证明不一致");
        }
    }

    record Resolved(AccountingRuleTrial.Plan plan, Schema schema, String inputProjectionMode, List<MappingSource> mappings,
                    FormalVoucherPresetService.Preset template) { }

    @Transactional(propagation = Propagation.MANDATORY)
    public CarryForwardSource lockCarryForward(long presetId, long versionNo, CarryForwardBinding expected) {
        return readCarryForward(presetId, versionNo, expected);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean canSelectCarryForward(long presetId, long versionNo, CarryForwardBinding expected) {
        try {
            readCarryForward(presetId, versionNo, expected);
            return true;
        } catch (BusinessException unavailable) {
            // 只读列表排除已失效版本。无法证实的存储故障继续交原错误处理。
            if (unavailable.status() == HttpStatus.CONFLICT) return false;
            throw unavailable;
        }
    }

    private CarryForwardSource readCarryForward(long presetId, long versionNo, CarryForwardBinding expected) {
        var mapper = mapper();
        var rule = lockPublished(mapper, new Reference(RecordType.ACCOUNTING_RULE_PRESET, presetId, versionNo));
        JsonNode definition = rule.definition();
        var resolved = resolve(mapper, definition, expected);
        // 采用与发布核同一份登记样例和结果。仅有样例标识及结果对象不足以证明全零或金额正确。
        var registered = trialSamples.require(catalog.requirePeriodForwardVersion(), expected);
        if (!AccountingRulePeriodPresetService.matchesRegisteredResults(registered, rule.trialProof())) {
            throw conflict("07平台规则缺少完整的登记样例及可核试算结果");
        }
        var dependencies = rule.trialProof().path("dependencies");
        requireTrialDependencyVersions(resolved, dependencies);
        requireCarryTrialCatalogs(expected.standard(), resolved.mappings(), dependencies);
        return new CarryForwardSource(Long.toString(presetId), Long.toString(versionNo), Long.toString(rule.sourceRevision()),
            definition, trialDefinitionDigest(rule.trialProof()), resolved.mappings(), resolved.template(), dependencies.deepCopy());
    }

    private static void requireCarryTrialCatalogs(AccountingStandard standard, List<MappingSource> mappings, JsonNode dependencies) {
        var subjects = dependencies.path("subjects");
        var subjectProof = subjects.path(0);
        var year = subjectProof.path("year");
        var version = subjectProof.path("versionCode");
        var sourceRevision = subjectProof.path("sourceRevision").textValue();
        if (subjects.size() != 1 || !standard.name().equals(subjectProof.path("accountingStandard").textValue())
            || !year.isIntegralNumber() || !year.canConvertToInt() || year.intValue() < 1 || year.intValue() > 9999
            || !nonBlank(version) || sourceRevision == null || !sourceRevision.matches("[0-9a-f]{64}")) {
            throw conflict("结转规则缺少可核的04发布试算目录");
        }
        var expectedAuxiliary = new HashSet<List<String>>();
        for (var mapping : mappings) {
            var target = mapping.definition().path("target");
            if ("SUBJECT_MAPPING_PRESET".equals(mapping.recordType())) {
                if (!year.equals(target.path("subjectYear")) || !version.equals(target.path("subjectVersionCode"))) {
                    throw conflict("结转科目映射与04发布试算目录不一致");
                }
            } else {
                var auxiliaryVersion = target.path("auxiliaryVersionNo");
                var dim = target.path("dimensionCode");
                var sourceDim = target.path("sourceDimensionCode");
                if (!positiveDecimalId(auxiliaryVersion) || !nonBlank(dim) || !nonBlank(sourceDim)) {
                    throw conflict("结转辅助映射缺少确切的05版本或维度");
                }
                expectedAuxiliary.add(List.of(auxiliaryVersion.textValue(), dim.textValue()));
                expectedAuxiliary.add(List.of(auxiliaryVersion.textValue(), sourceDim.textValue()));
            }
        }
        if (expectedAuxiliary.stream().map(List::getFirst).distinct().count() > 1) {
            throw conflict("结转规则的试算依赖混用了多个05发布版");
        }
        for (var proof : dependencies.path("auxiliaryTypes")) {
            var auxiliaryVersion = proof.path("versionNo");
            var dim = proof.path("dimCode");
            if (!positiveDecimalId(auxiliaryVersion) || !nonBlank(dim)
                || !expectedAuxiliary.remove(List.of(auxiliaryVersion.textValue(), dim.textValue()))) {
                throw conflict("结转辅助映射与05发布试算范围不一致");
            }
        }
        if (!expectedAuxiliary.isEmpty()) throw conflict("结转规则缺少全部05发布试算维度");
    }

    /** 试算和采用共用事件、映射和模板解析，避免把不具备采用资格的旧版本用于发布。 */
    Resolved lockTrialPlan(JsonNode definition, CarryForwardBinding expected) {
        var resolved = resolve(mapper(), definition, expected);
        var display = resolved.template().definition();
        if (!"会计期间".equals(display.businessModule()) || !"期末结转".equals(display.businessType())
            || !"GL".equals(display.voucherTypeCode())) {
            throw conflict("期间结转规则须绑定已发布的期末结转记账凭证展示模板");
        }
        return resolved;
    }

    private Resolved resolve(AccountingRulePresetSourceMapper mapper, JsonNode definition, CarryForwardBinding expected) {
        var event = catalog.requirePeriodForwardVersion();
        String eventTypeId = Long.toString(event.eventTypeId());
        String typeVersionId = Long.toString(event.typeVersionId());
        requireEvent(definition, eventTypeId, typeVersionId);
        requireCarryForwardBinding(definition.path("compatibility"), expected);
        var selectable = catalog.listSelectable().types().stream()
            .filter(type -> eventTypeId.equals(type.eventTypeId()))
            .flatMap(type -> type.versions().stream())
            .filter(version -> typeVersionId.equals(version.typeVersionId()))
            .findFirst().orElseThrow(AccountingRulePresetSources::invalidStored);
        return resolve(mapper, definition, expected.standard(), eventTypeId, typeVersionId, selectable.fields());
    }

    /** 资产试算锁定正式依赖，试算模型可读取与企业接收开放是两项独立资格。 */
    Resolved lockAssetPostingTrialPlan(JsonNode definition, AccountingStandard standard,
        AccountingEventTypeCatalog.AssetTrialVersion event) {
        return lockAssetTrialPlan(definition, standard, event, "资产入账");
    }

    Resolved lockAssetDepreciationTrialPlan(JsonNode definition, AccountingStandard standard,
        AccountingEventTypeCatalog.AssetTrialVersion event) {
        return lockAssetTrialPlan(definition, standard, event, "折旧计提");
    }

    Resolved lockAssetDisposalTrialPlan(JsonNode definition, AccountingStandard standard, String disposalMethod) {
        String templateCode = disposalTemplateCode(disposalMethod);
        JsonNode compatibility = definition.path("compatibility");
        if (standard == null || !compatibility.isObject()
            || !same(compatibility, "accountingStandard", standard.name())
            || !same(compatibility, "disposalMethod", disposalMethod)) {
            throw conflict("资产处置规则的准则或处置方式不一致");
        }
        var event = catalog.requireAssetDisposalTrialVersion();
        requireEvent(definition, event.eventTypeId(), event.typeVersionId());
        var resolved = resolve(mapper(), definition, standard, event.eventTypeId(), event.typeVersionId(),
            AccountingEventTypeCatalog.trialEffectFields(event.fields()));
        requireDisposalSources(resolved, disposalMethod, templateCode);
        return resolved;
    }

    /** 关闭企业接收的资金首版可试算。现有发布锁读保持在同一主事务。 */
    Resolved lockFundTrialPlan(JsonNode definition, AccountingStandard standard, PlatformFundTrialFacts.Action action,
                               AccountingEventTypeCatalog.EventTypeView event) {
        var expected = fundTemplate(action);
        JsonNode compatibility = definition.path("compatibility");
        if (standard == null || !same(compatibility, "accountingStandard", standard.name())
            || event == null || !expected.code().equals(event.eventTypeCode()) || event.versions().size() != 1) {
            throw conflict("资金规则的准则或已登记场景无法核实");
        }
        var version = event.versions().getFirst();
        if (!"1".equals(version.versionNo())) throw conflict("资金规则须绑定原平台试算事件首版");
        requireEvent(definition, event.eventTypeId(), version.typeVersionId());

        var resolved = resolve(mapper(), definition, standard, event.eventTypeId(), version.typeVersionId(),
            AccountingEventTypeCatalog.trialEffectFields(version.fields()));
        requireFundTemplate(resolved.template(), expected);
        return resolved;
    }

    record FundTemplate(String code, String businessType, String voucherTypeCode) { }

    static FundTemplate fundTemplate(PlatformFundTrialFacts.Action action) {
        return switch (action) {
            case RECEIPT -> new FundTemplate("FUND_RECEIPT", "收款", "REC");
            case PAYMENT -> new FundTemplate("FUND_PAYMENT", "付款", "PAY");
            case TRANSFER -> new FundTemplate("FUND_TRANSFER", "内部转账", "TRF");
            case null -> throw conflict("平台资金规则缺少真实业务场景");
        };
    }

    static void requireFundTemplate(FormalVoucherPresetService.Preset template, FundTemplate expected) {
        if (template == null || template.definition() == null || !expected.code().equals(template.templateCode())
            || !"资金管理".equals(template.definition().businessModule())
            || !expected.businessType().equals(template.definition().businessType())
            || !expected.voucherTypeCode().equals(template.definition().voucherTypeCode())) {
            throw conflict("资金展示模板与实际场景、业务类型或凭证字不一致");
        }
    }


    private static String disposalTemplateCode(String disposalMethod) {
        if ("出售".equals(disposalMethod)) return "ASSET_SALE";
        if ("报废".equals(disposalMethod)) return "ASSET_SCRAP";
        throw conflict("资产处置规则须绑定出售或报废方式");
    }

    private static void requireDisposalSources(Resolved resolved, String disposalMethod, String templateCode) {
        // 正式模板锁读取已核实处置类别和记账凭证类型，这里用稳定码区分出售和报废。
        if (!templateCode.equals(resolved.template().templateCode())) {
            throw conflict("展示模板与资产处置方式不一致");
        }
        for (MappingSource mapping : resolved.mappings()) {
            if (!disposalMethod.equals(PlatformAccountingMappingDefinition.dispositionMethod(mapping.definition().path("conditions")))) {
                throw conflict("科目或辅助映射与资产处置方式不一致");
            }
        }
    }

    private Resolved lockAssetTrialPlan(JsonNode definition, AccountingStandard standard,
        AccountingEventTypeCatalog.AssetTrialVersion event, String businessType) {
        requireEvent(definition, event.eventTypeId(), event.typeVersionId());
        var resolved = resolve(mapper(), definition, standard, event.eventTypeId(), event.typeVersionId(), event.fields());
        var template = resolved.template().definition();
        if (!"固定资产".equals(template.businessModule()) || !businessType.equals(template.businessType())) {
            throw conflict("固定资产规则须绑定已发布的" + businessType + "展示模板");
        }
        return resolved;
    }

    private Resolved resolve(AccountingRulePresetSourceMapper mapper, JsonNode definition, AccountingStandard standard,
        String eventTypeId, String typeVersionId, List<AccountingEventTypeCatalog.FieldView> visibleFields) {
        var schema = expressionSchema(visibleFields, definition.path("grouping"));
        var plan = compileRuleBody(definition, schema);

        var mappings = new ArrayList<MappingSource>();
        for (Reference reference : mappingReferences(definition.path("mappingSources"))) {
            var mapping = lockPublished(mapper, reference);
            requireEvent(mapping.definition(), eventTypeId, typeVersionId);
            if (!standard.name().equals(mapping.definition().path("accountingStandard").textValue())
                || !nonBlank(mapping.definition().path("roleKey"))
                || !mapping.definition().path("conditions").isContainerNode()) {
                throw conflict("规则映射的准则、角色或适用条件无法核实");
            }
            mappings.add(new MappingSource(reference.type().name(), Long.toString(reference.presetId()),
                Long.toString(reference.versionNo()), Long.toString(mapping.sourceRevision()), mapping.templateCode(),
                mapping.versionCode(), mapping.definition()));
        }
        JsonNode template = definition.path("templateSource");
        if (!template.isObject() || template.size() != 2) throw conflict("平台规则缺少确切的业务凭证模板来源");
        var voucherTemplate = voucherTemplates.lockRuleTemplateSource(id(template.path("presetId")), id(template.path("versionNo")));
        return new Resolved(plan, schema, definition.path("inputProjectionMode").textValue(),
            List.copyOf(mappings), voucherTemplate);
    }

    private static void requireCarryForwardBinding(JsonNode compatibility, CarryForwardBinding expected) {
        if (!compatibility.isObject() || expected == null || expected.standard() == null
            || !expected.standard().name().equals(compatibility.path("accountingStandard").textValue())
            || !same(compatibility, "ruleType", expected.ruleType()) || !same(compatibility, "sourceAccount", expected.sourceAccount())
            || !same(compatibility, "targetAccount", expected.targetAccount()) || !same(compatibility, "direction", expected.direction())) {
            throw conflict("07规则的准则、结转用途、原科目或借贷方向与08模板不一致");
        }
    }

    private static boolean same(JsonNode definition, String field, String expected) {
        return expected != null && expected.equals(definition.path(field).textValue());
    }

    private static void requireEvent(JsonNode definition, String eventTypeId, String typeVersionId) {
        if (!eventTypeId.equals(definition.path("eventTypeId").textValue())
            || !typeVersionId.equals(definition.path("typeVersionId").textValue())) {
            throw conflict("平台规则或映射未绑定确切的07事件版本");
        }
    }

    private static Schema expressionSchema(List<AccountingEventTypeCatalog.FieldView> visibleFields, JsonNode grouping) {
        var fields = new HashMap<Field, Type>();
        var lineFields = new HashMap<String, Type>();
        for (var catalogField : visibleFields) {
            Type type = switch (catalogField.dataType()) {
                case "DECIMAL", "INTEGER" -> Type.AMOUNT;
                case "STRING", "ID" -> Type.TEXT;
                case "DATE" -> Type.DATE;
                case "BOOLEAN" -> Type.BOOLEAN;
                default -> null;
            };
            if (type == null) continue;
            Scope scope = Scope.valueOf(catalogField.scope());
            fields.put(new Field(scope, catalogField.fieldCode()), type);
            if (scope == Scope.LINE) lineFields.put(catalogField.fieldCode(), type);
        }
        // GROUP只暴露版本正文声明且事件字典允许的分组字段，不让公式读取组内任意一行。
        JsonNode groupFields = grouping.get("fieldCodes");
        if (groupFields != null) {
            if (!groupFields.isArray()) throw conflict("结转规则的分组字段清单无效");
            for (JsonNode fieldCode : groupFields) {
                String code = fieldCode.textValue();
                Type type = lineFields.get(code);
                if (type == null || fields.putIfAbsent(new Field(Scope.GROUP, code), type) != null) {
                    throw conflict("结转规则使用了未登记或重复的分组字段");
                }
            }
        }
        return new Schema(Map.copyOf(fields), Map.of("lines", Map.copyOf(lineFields)));
    }

    private static AccountingRuleTrial.Plan compileRuleBody(JsonNode definition, Schema schema) {
        LocalDate start = date(definition.path("validFrom"));
        JsonNode end = definition.get("validTo");
        LocalDate finish = end == null || end.isNull() ? null : date(end);
        if (finish != null && finish.isBefore(start)) throw conflict("平台期间规则的适用日期范围无效");
        JsonNode priority = definition.path("priority");
        JsonNode entries = definition.path("entryRules");
        if (!priority.isIntegralNumber() || !priority.canConvertToInt() || !definition.path("conditions").isContainerNode()
            || !definition.path("grouping").isObject() || !entries.isArray() || entries.isEmpty()) {
            throw conflict("平台规则缺少确切优先级、条件、分组或实际分录");
        }
        return AccountingRuleTrial.compile(start, finish, definition.path("conditions"), entries, schema);
    }

    private static LocalDate date(JsonNode value) {
        try {
            var date = LocalDate.parse(value.asText(""));
            if (date.getYear() >= 1000 && date.getYear() <= 9999) return date;
        } catch (DateTimeParseException malformed) {
            // 已发布规则应能原样转换为同版的企业 DATE。
        }
        throw conflict("平台规则适用日期无效");
    }

    private static List<Reference> mappingReferences(JsonNode source) {
        if (!source.isArray()) throw conflict("平台规则缺少映射来源清单");
        var references = new ArrayList<Reference>();
        var seen = new HashSet<Reference>();
        for (JsonNode node : source) {
            RecordType type = switch (node.path("recordType").asText("")) {
                case "SUBJECT_MAPPING_PRESET" -> RecordType.SUBJECT_MAPPING_PRESET;
                case "AUX_MAPPING_PRESET" -> RecordType.AUX_MAPPING_PRESET;
                default -> throw conflict("平台规则引用了未登记的映射类型");
            };
            var reference = new Reference(type, id(node.path("presetId")), id(node.path("versionNo")));
            if (!seen.add(reference)) throw conflict("平台规则包含重复的映射来源");
            references.add(reference);
        }
        // 多条规则共用同一平台映射时，按同一键序加锁。
        references.sort(java.util.Comparator.comparing(Reference::type).thenComparingLong(Reference::presetId)
            .thenComparingLong(Reference::versionNo));
        return references;
    }

    private Published lockPublished(AccountingRulePresetSourceMapper mapper, Reference reference) {
        var source = mapper.lockExact(reference.type().name(), reference.presetId(), reference.versionNo());
        if (source == null) throw conflict("找不到指定的07平台来源及确切发布版本");
        if (!Integer.valueOf(1).equals(source.enabled()) || !Long.toString(reference.versionNo()).equals(source.currentVersionNo())
            || source.versionRevision() == null || source.versionRevision() < reference.versionNo()
            || source.sourceRevision() == null || source.sourceRevision() < source.versionRevision()
            || source.versionCode() == null || source.versionCode().isBlank() || source.code() == null) {
            throw conflict("07平台来源已停用、换版或缺少有效发布记录");
        }
        if (source.content() == null) throw invalidStored();
        String code = new String(source.code(), StandardCharsets.UTF_8);
        if (code.isBlank() || !Arrays.equals(source.code(), code.getBytes(StandardCharsets.UTF_8))) throw invalidStored();
        try {
            JsonNode content = JSON.readTree(source.content());
            if (content == null || !content.isObject()) throw invalidStored();
            JsonNode definition = content.path("definition");
            // 08采用和01自动初始化都会据此建立企业规则，须先确认试算对应所选正版本的原正文。
            if (reference.type() == RecordType.ACCOUNTING_RULE_PRESET) {
                if (!content.has("trialProof")) throw conflict("07平台规则没有与该版正文绑定的发布试算证明");
                var proof = content.path("trialProof");
                if (content.size() != 3 || !matchesPublishedTrialProof(definition, proof)) {
                    throw invalidStored();
                }
            } else if (content.size() != 2) {
                throw invalidStored();
            }
            JsonNode publication = content.path("publication");
            JsonNode result = publication.path("result");
            id(publication.path("actorId"));
            String requestKey = publication.path("requestKey").textValue();
            Long previousRevision = reference.versionNo() == 1 && source.versionRevision() == 1
                ? null : source.versionRevision() - 1;
            if (!definition.isObject() || definition.isEmpty() || !publication.isObject() || publication.size() != 4
                || requestKey == null || !requestKey.matches("[A-Za-z0-9._:-]{1,128}") || result.size() != 3
                || !Long.toString(reference.presetId()).equals(result.path("presetId").textValue())
                || !Long.toString(reference.versionNo()).equals(result.path("sourceVersionNo").textValue())
                || !source.versionRevision().toString().equals(result.path("revision").textValue())
                || !publicationDigest(reference.type().name(), code, previousRevision, source.versionCode(), definition)
                    .equals(publication.path("requestSha256").textValue())) {
                throw invalidStored();
            }
            return new Published(code, source.versionCode(), source.sourceRevision(), definition, content.get("trialProof"));
        } catch (JsonProcessingException | IllegalArgumentException malformed) {
            throw invalidStored();
        }
    }

    static String publicationDigest(String recordType, String code, Long expectedRevision, String versionCode,
                                    JsonNode definition) {
        var request = JSON.createObjectNode().put("recordType", recordType).put("action", "PUBLISH")
            .put("templateCode", code);
        if (expectedRevision == null) request.putNull("expectedRevision");
        else request.put("expectedRevision", expectedRevision.toString());
        request.put("versionCode", versionCode).set("definition", canonical(definition));
        return sha256(request);
    }

    static String trialDefinitionDigest(JsonNode definition) {
        return sha256(canonical(definition));
    }

    boolean matchesPublishedTrialProof(JsonNode definition, JsonNode proof) {
        return matchesTrialProof(definition, proof)
            && (!proof.path("dependencies").has("disposalGainLoss")
                || catalog.isAssetDisposalType(definition.path("eventTypeId").textValue())
                    && matchesDisposalGainLossProof(definition, proof.path("dependencies")))
            && assetSamples.matchesStoredProof(definition, proof)
            && fundSamples.matchesStoredProof(catalog, definition, proof);
    }

    private static boolean matchesDisposalGainLossProof(JsonNode definition, JsonNode dependencies) {
        var evidence = dependencies.path("disposalGainLoss");
        var compatibility = definition.path("compatibility");
        var subject = dependencies.path("subjects").path(0);
        String digest = evidence.path("configurationSha256").asText("");
        String subjectDigest = evidence.path("subjectVersionSha256").asText("");
        if (!evidence.isObject() || evidence.size() != 14 || dependencies.path("subjects").size() != 1
            || !digest.matches("[0-9a-f]{64}") || !subjectDigest.matches("[0-9a-f]{64}")
            || !nonBlank(evidence.path("mappingCode")) || !nonBlank(evidence.path("gainSubjectCode"))
            || !nonBlank(evidence.path("lossSubjectCode")) || !nonBlank(evidence.path("subjectVersionCode"))
            || !evidence.path("subjectYear").isInt() || !evidence.path("subjectYear").equals(subject.path("year"))
            || !evidence.path("subjectVersionCode").equals(subject.path("versionCode"))
            || !evidence.path("subjectVersionSha256").equals(subject.path("sourceRevision"))
            || !evidence.path("accountingStandard").equals(subject.path("accountingStandard"))
            || !evidence.path("accountingStandard").equals(compatibility.path("accountingStandard"))
            || !evidence.path("disposalMethod").equals(compatibility.path("disposalMethod"))
            || !List.of("出售", "报废").contains(evidence.path("disposalMethod").asText(""))
            || !"CREDIT".equals(evidence.path("gainDirection").textValue())
            || !"DEBIT".equals(evidence.path("lossDirection").textValue())) return false;
        for (var mapping : dependencies.path("mappings")) {
            if ("SUBJECT_MAPPING_PRESET".equals(mapping.path("recordType").textValue())
                && evidence.path("presetId").equals(mapping.path("presetId"))
                && evidence.path("versionNo").equals(mapping.path("versionNo"))
                && evidence.path("sourceRevision").equals(mapping.path("sourceRevision"))
                && positiveDecimalId(evidence.path("presetId")) && positiveDecimalId(evidence.path("versionNo"))
                && positiveDecimalId(evidence.path("sourceRevision"))) return true;
        }
        return false;
    }

    static boolean matchesTrialProof(JsonNode definition, JsonNode proof) {
        if (!definition.isObject() || proof == null || !proof.isObject()
            || !trialDefinitionDigest(definition).equals(proof.path("definitionSha256").textValue())
            || !nonBlank(definition.path("eventTypeId")) || !nonBlank(definition.path("typeVersionId"))
            || !definition.path("eventTypeId").equals(proof.path("eventTypeId"))
            || !definition.path("typeVersionId").equals(proof.path("typeVersionId"))) return false;
        JsonNode dependencies = proof.path("dependencies");
        if (!dependencies.path("subjects").isArray() || dependencies.path("subjects").isEmpty()
            || !dependencies.path("auxiliaryTypes").isArray() || !dependencies.path("mappings").isArray()) return false;
        // 试算应覆盖规则正文引用的每个确切映射版。显示名或新发布版相同也不能替代当时版本。
        if (!matchesMappingProofs(definition.path("mappingSources"), dependencies.path("mappings"))) return false;
        JsonNode template = dependencies.path("template");
        JsonNode templateRef = definition.path("templateSource");
        if (!template.isObject() || !nonBlank(templateRef.path("presetId")) || !nonBlank(templateRef.path("versionNo"))
            || !templateRef.path("presetId").equals(template.path("presetId"))
            || !templateRef.path("versionNo").equals(template.path("versionNo"))
            || !positiveDecimalId(template.path("sourceRevision"))) return false;
        JsonNode samples = proof.path("samples");
        if (!samples.isArray() || samples.isEmpty()) return false;
        var sampleKeys = new HashSet<List<String>>();
        for (JsonNode sample : samples) {
            String code = sample.path("sampleCode").textValue();
            String version = sample.path("versionNo").textValue();
            String digest = sample.path("sampleSha256").textValue();
            if (code == null || code.isBlank() || version == null || !version.matches("[1-9][0-9]{0,18}")
                || digest == null || !digest.matches("[0-9a-f]{64}") || !sample.path("result").isObject()
                || !sampleKeys.add(List.of(code, version))) return false;
        }
        return true;
    }

    private static boolean matchesMappingProofs(JsonNode references, JsonNode proofs) {
        if (!references.isArray() || references.size() != proofs.size()) return false;
        var expected = new HashSet<List<String>>();
        for (JsonNode reference : references) {
            var key = mappingKey(reference);
            if (key == null || !expected.add(key)) return false;
        }
        for (JsonNode proof : proofs) {
            var key = mappingKey(proof);
            if (key == null || !expected.remove(key) || !positiveDecimalId(proof.path("sourceRevision"))) return false;
        }
        return expected.isEmpty();
    }

    private static List<String> mappingKey(JsonNode value) {
        String type = value.path("recordType").textValue();
        JsonNode presetId = value.path("presetId");
        JsonNode versionNo = value.path("versionNo");
        if (!"SUBJECT_MAPPING_PRESET".equals(type) && !"AUX_MAPPING_PRESET".equals(type)
            || !positiveDecimalId(presetId) || !positiveDecimalId(versionNo)) return null;
        return List.of(type, presetId.textValue(), versionNo.textValue());
    }

    private static boolean positiveDecimalId(JsonNode value) {
        String text = value.textValue();
        if (text == null || !text.matches("[1-9][0-9]{0,18}")) return false;
        try {
            return Long.parseLong(text) > 0;
        } catch (NumberFormatException overflow) {
            return false;
        }
    }

    private static String sha256(JsonNode value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(value)));
        } catch (NoSuchAlgorithmException | JsonProcessingException failure) {
            throw new IllegalStateException("无法校验平台规则发布摘要", failure);
        }
    }

    private static JsonNode canonical(JsonNode node) {
        if (node.isObject()) {
            var ordered = JSON.createObjectNode();
            var fields = new java.util.TreeMap<String, JsonNode>();
            node.fields().forEachRemaining(field -> fields.put(field.getKey(), field.getValue()));
            fields.forEach((key, value) -> ordered.set(key, canonical(value)));
            return ordered;
        }
        if (node.isArray()) {
            var ordered = JSON.createArrayNode();
            node.forEach(value -> ordered.add(canonical(value)));
            return ordered;
        }
        return node;
    }

    private static boolean nonBlank(JsonNode value) {
        return value.isTextual() && !value.textValue().isBlank();
    }

    private static long id(JsonNode node) {
        String text = node.textValue();
        if (text != null && text.matches("[1-9][0-9]{0,18}")) {
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException malformed) {
                // SQL标识超过有符号BIGINT。
            }
        }
        throw conflict("平台来源缺少有效的确切身份或版号");
    }

    private AccountingRulePresetSourceMapper mapper() {
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        Object bound = TransactionSynchronizationManager.getResource(primary);
        if (environment == null || environment.getDataSource() != primary
            || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)
            || sessions.getExecutorType() != ExecutorType.SIMPLE
            || !(bound instanceof ConnectionHolder holder)
            || !TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
            || sessions.getConnection() != holder.getConnection()) {
            throw new TenantLifecycleFenceException("平台规则来源未绑定原主连接事务");
        }
        return sessions.getMapper(AccountingRulePresetSourceMapper.class);
    }

    private static BusinessException conflict(String message) {
        return new BusinessException(52033, message, HttpStatus.CONFLICT);
    }

    private static TenantLifecycleFenceException invalidStored() {
        return new TenantLifecycleFenceException("平台规则发布记录缺少可核实正文或收据");
    }
}
