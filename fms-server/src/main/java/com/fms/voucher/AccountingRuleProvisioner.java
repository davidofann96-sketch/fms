package com.fms.voucher;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.auth.PlatformIdentityAuthorizationReader;
import com.fms.auxiliary.AuxiliaryValueNameKey;
import com.fms.businessvoucher.FormalVoucherTemplateService.ProvisionedTemplate;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantService.ProvisioningContext;
import com.fms.tenant.TenantTableRouteService.RuleInitializationScope;
import com.fms.voucher.AccountingRulePresetSources.InitializationSource;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 01自动建账写入07企业规则和当次已采用的企业版本引用。 */
@Service
public class AccountingRuleProvisioner {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final SqlSessionTemplate sessions;
    private final PlatformIdentityAuthorizationReader identities;

    AccountingRuleProvisioner(SqlSessionTemplate sessions, PlatformIdentityAuthorizationReader identities) {
        this.sessions = sessions;
        this.identities = identities;
    }

    public record Origin(String sourceType, String sourceCode, String presetId, String sourceVersionNo, String sourceRevision,
                         String sourceVersionCode, String definitionSha256, String trialProofSha256) { }

    public record MappingVersion(String mappingKind, String mappingId, String mappingVersionId, String versionNo) { }

    public record TemplateVersion(String sourceKind, String templateId, String templateVersionNo, String historyId) { }

    public record Copy(String ruleId, String ruleVersionId, String versionNo, Origin origin,
                       List<MappingVersion> mappingVersions, TemplateVersion templateVersion) { }

    private enum Purpose {
        GENERAL_ACCOUNTING_RULE("07"), FUND_VOUCHER_RULE("12");

        final String owner;
        Purpose(String owner) { this.owner = owner; }
    }

    private record Plan(Purpose purpose, Origin origin, byte[] nameKey, AccountingRuleProvisioningMapper.VersionRow row,
                        List<MappingVersion> mappings, TemplateVersion template, JsonNode definition, JsonNode source) { }

    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public List<Copy> adopt(ProvisioningContext context) {
        var rules = ProvisioningContext.requireForMapper(context).getLockedAccountingRuleSources();
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (environment == null || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)
            || sessions.getExecutorType() != ExecutorType.SIMPLE) throw mismatch();
        context.requireMapperSource(environment.getDataSource());
        context.assertBound(sessions.getConnection());
        if (!Objects.equals(identities.requireCurrentTenantCreationActor(true).userId(), context.getCreatedByUserId())) {
            throw mismatch();
        }
        var mapper = sessions.getMapper(AccountingRuleProvisioningMapper.class);
        if (mapper.hasRules(context)) throw mismatch();
        requireDistinctNames(rules);
        var adopted = new ArrayList<Copy>(rules.size());
        for (var rule : rules) {
            adopted.add(persist(context, mapper, project(rule, context.getFrozenBusinessYear(),
                context.getProvisionedSubjectVersionCode(), context.getOperationId(), context.getProvisionedAccountingMappings(),
                context.requireProvisionedVoucherTemplate(rule.voucherTemplate().presetId()))));
        }
        return List.copyOf(adopted);
    }

    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public List<Copy> adoptManualRules(RuleInitializationScope scope, List<InitializationSource> rules,
        int year, String subjectVersion, String operationId, List<AccountingMappingProvisioner.Copy> mappings,
        List<ProvisionedTemplate> templates) {
        scope.requireMapperSession(sessions);
        requireDistinctNames(rules);
        var mapper = sessions.getMapper(AccountingRuleProvisioningMapper.class);
        var result = new ArrayList<Copy>(rules.size());
        for (var rule : rules) {
            var matching = templates.stream().filter(template ->
                rule.voucherTemplate().presetId().equals(template.result().sourcePreset().presetId())).toList();
            if (matching.size() != 1) throw mismatch();
            var plan = project(rule, year, subjectVersion, operationId, mappings, matching.getFirst());
            result.add(adoptManualCopy(scope, mapper, plan));
        }
        scope.requireMapperSession(sessions);
        return List.copyOf(result);
    }

    static byte[] nameKey(String name) {
        if (name == null || !StandardCharsets.UTF_8.newEncoder().canEncode(name)
            || name.codePointCount(0, name.length()) > 128) {
            throw new TenantLifecycleFenceException("07会计规则须有不超过128个有效Unicode码点的发布原名");
        }
        byte[] key = AuxiliaryValueNameKey.forStoredName(name);
        if (key.length == 0) throw new TenantLifecycleFenceException("07会计规则发布原名不能为空");
        return key;
    }

    public static void requireDistinctNames(List<InitializationSource> rules) {
        var occupied = new HashSet<List<String>>();
        for (var rule : rules) {
            byte[] key = nameKey(rule.definition().path("ruleName").textValue());
            if (!occupied.add(List.of(purpose(rule).name(), HexFormat.of().formatHex(key)))) {
                throw new BusinessException(1092, "07初始化方案含同一用途的重复规则名称", HttpStatus.CONFLICT);
            }
        }
    }

    private static Purpose purpose(InitializationSource rule) {
        return switch (rule.member().scenario()) {
            case ASSET_POSTING, ASSET_DEPRECIATION, ASSET_SALE, ASSET_SCRAP -> Purpose.GENERAL_ACCOUNTING_RULE;
            case FUND_RECEIPT, FUND_PAYMENT, FUND_TRANSFER -> Purpose.FUND_VOUCHER_RULE;
        };
    }

    private static Plan project(InitializationSource rule, int year, String subjectVersion, String operationId,
        List<AccountingMappingProvisioner.Copy> actualMappings, ProvisionedTemplate actualTemplate) {
        var original = rule.definition();
        var name = original.path("ruleName").textValue();
        byte[] nameKey = nameKey(name);
        var mappings = rule.mappings().stream().map(source -> {
            var origin = AccountingMappingProvisioner.origin(source);
            var copy = actualMappings.stream().filter(candidate -> origin.equals(candidate.origin())).findFirst()
                .orElseThrow(AccountingRuleProvisioner::mismatch);
            return new MappingVersion(copy.mappingKind(), copy.mappingId(), copy.mappingVersionId(), copy.versionNo());
        }).toList();
        var frozenTemplate = rule.voucherTemplate();
        var adopted = actualTemplate.result().sourcePreset();
        if (!frozenTemplate.templateCode().equals(actualTemplate.templateCode())
            || !frozenTemplate.sourceVersionNo().equals(adopted.sourceVersionNo())
            || !frozenTemplate.sourceRevision().equals(adopted.sourceRevision())) throw mismatch();
        var template = new TemplateVersion("MAPPING", actualTemplate.result().templateId(),
            actualTemplate.result().templateVersionNo(), actualTemplate.historyId());

        ObjectNode body = JSON.createObjectNode().put("subjectYear", year).put("subjectVersionCode", subjectVersion);
        for (String field : List.of("conditions", "grouping", "compatibility", "inputProjectionMode")) {
            if (original.has(field)) body.set(field, original.get(field));
        }
        body.set("templateVersion", JSON.valueToTree(template));
        body.set("mappingVersions", JSON.valueToTree(mappings));
        var entries = body.putArray("entryRules");
        for (var entry : original.path("entryRules")) {
            if (!(entry instanceof ObjectNode sourceEntry)) throw mismatch();
            var enterpriseEntry = sourceEntry.deepCopy();
            enterpriseEntry.put("sourceEntryRuleKey", sourceEntry.path("entryRuleKey").textValue())
                .put("entryRuleKey", UUID.randomUUID().toString().replace("-", ""));
            entries.add(enterpriseEntry);
        }

        var origin = new Origin("ACCOUNTING_RULE_PRESET", rule.member().ruleCode(), rule.presetId(), rule.versionNo(), rule.sourceRevision(),
            rule.versionCode(), rule.contentSha256(), rule.trialProofSha256());
        ObjectNode source = JSON.valueToTree(origin);
        source.put("owner", "PLATFORM").put("operationId", operationId);
        LocalDate from = LocalDate.parse(original.path("validFrom").textValue());
        var end = original.path("validTo");
        LocalDate to = end.isNull() || end.isMissingNode() ? null : LocalDate.parse(end.textValue());
        var row = new AccountingRuleProvisioningMapper.VersionRow(name, Long.parseLong(original.path("eventTypeId").textValue()),
            Long.parseLong(original.path("typeVersionId").textValue()), from, to, original.path("priority").intValue(),
            body.toString(), source.toString());
        return new Plan(purpose(rule), origin, nameKey, row, mappings, template, body, source);
    }

    private static Copy persist(ProvisioningContext context, AccountingRuleProvisioningMapper mapper, Plan plan) {
        var master = new AccountingRuleProvisioningMapper.Generated();
        var version = new AccountingRuleProvisioningMapper.Generated();
        var row = plan.row();
        var purpose = plan.purpose();
        String algorithm = AuxiliaryValueNameKey.ALGORITHM_VERSION;
        if (mapper.insertMaster(context, purpose.name(), purpose.owner, row.name(), plan.nameKey(), algorithm, master) != 1
            || master.id == null || master.id <= 0 || mapper.insertVersion(context, master.id, row, version) != 1
            || version.id == null || version.id <= 0 || master.id.equals(version.id)) throw mismatch();
        var saved = mapper.findVersion(context, version.id);
        if (saved == null || saved.ruleId() != master.id || saved.versionId() != version.id) throw mismatch();
        return verifiedCopy(plan, saved, true);
    }

    private static Copy adoptManualCopy(RuleInitializationScope scope, AccountingRuleProvisioningMapper mapper, Plan plan) {
        var purpose = plan.purpose();
        var row = plan.row();
        var candidates = sql(scope, () -> mapper.findManualCandidates(scope, purpose.name(), plan.nameKey(), plan.origin()));
        if (candidates.size() > 1) throw mismatch();
        if (!candidates.isEmpty()) {
            var saved = sql(scope, () -> mapper.findManualVersion(scope, candidates.getFirst()));
            if (saved == null || saved.ruleId() != candidates.getFirst()) throw mismatch();
            return verifiedCopy(plan, saved, false);
        }
        var master = new AccountingRuleProvisioningMapper.Generated();
        var version = new AccountingRuleProvisioningMapper.Generated();
        if (sql(scope, () -> mapper.insertManualMaster(scope, purpose.name(), purpose.owner, row.name(),
            plan.nameKey(), AuxiliaryValueNameKey.ALGORITHM_VERSION, master)) != 1 || master.id == null || master.id <= 0
            || sql(scope, () -> mapper.insertManualVersion(scope, master.id, row, version)) != 1
            || version.id == null || version.id <= 0 || master.id.equals(version.id)) throw mismatch();
        var saved = sql(scope, () -> mapper.findManualVersion(scope, master.id));
        if (saved == null || saved.ruleId() != master.id || saved.versionId() != version.id) throw mismatch();
        return verifiedCopy(plan, saved, true);
    }

    private static <T> T sql(RuleInitializationScope scope, Supplier<T> statement) {
        scope.beforeSql();
        T result = statement.get();
        scope.afterSql();
        return result;
    }

    private static Copy verifiedCopy(Plan plan, AccountingRuleProvisioningMapper.Saved saved, boolean written) {
        var purpose = plan.purpose();
        var row = plan.row();
        if (saved.ruleId() <= 0 || saved.versionId() <= 0 || saved.ruleId() == saved.versionId()
            || !purpose.name().equals(saved.purpose()) || !purpose.owner.equals(saved.owner()) || !row.name().equals(saved.name())
            || !Arrays.equals(plan.nameKey(), saved.nameKey()) || !AuxiliaryValueNameKey.ALGORITHM_VERSION.equals(saved.algorithm())
            || row.eventTypeId() != saved.eventTypeId() || row.typeVersionId() != saved.typeVersionId()
            || !row.validFrom().equals(saved.validFrom()) || !Objects.equals(row.validTo(), saved.validTo())
            || row.priority() != saved.priority() || (written
                ? !sameJson(plan.definition(), saved.definitionJson()) || !sameJson(plan.source(), saved.sourceJson())
                : !sameExistingCopy(plan, saved))) throw mismatch();
        return new Copy(Long.toString(saved.ruleId()), Long.toString(saved.versionId()), "1",
            plan.origin(), plan.mappings(), plan.template());
    }

    private static boolean sameExistingCopy(Plan plan, AccountingRuleProvisioningMapper.Saved saved) {
        try {
            if (saved.definitionJson() == null || saved.sourceJson() == null
                || !(JSON.readTree(saved.definitionJson()) instanceof ObjectNode actualDefinition)
                || !(JSON.readTree(saved.sourceJson()) instanceof ObjectNode actualSource)) return false;
            var expectedDefinition = plan.definition().deepCopy();
            var actualEntries = actualDefinition.path("entryRules");
            var expectedEntries = expectedDefinition.path("entryRules");
            if (!actualEntries.isArray() || actualEntries.size() != expectedEntries.size()) return false;
            var keys = new HashSet<String>();
            for (int index = 0; index < actualEntries.size(); index++) {
                if (!(actualEntries.get(index) instanceof ObjectNode entry)) return false;
                String key = entry.path("entryRuleKey").textValue();
                if (key == null || !key.matches("[0-9a-f]{32}") || !keys.add(key)) return false;
                entry.remove("entryRuleKey");
                ((ObjectNode) expectedEntries.get(index)).remove("entryRuleKey");
            }
            String operation = actualSource.path("operationId").textValue();
            if (operation == null || !UUID.fromString(operation).toString().equals(operation)) return false;
            var expectedSource = (ObjectNode) plan.source().deepCopy();
            expectedSource.remove("operationId");
            actualSource.remove("operationId");
            return expectedDefinition.equals(actualDefinition) && expectedSource.equals(actualSource);
        } catch (JsonProcessingException | IllegalArgumentException invalid) {
            return false;
        }
    }

    private static boolean sameJson(JsonNode expected, String actual) {
        if (actual == null) return false;
        try { return expected.equals(JSON.readTree(actual)); }
        catch (JsonProcessingException invalid) { return false; }
    }

    private static TenantLifecycleFenceException mismatch() {
        return new TenantLifecycleFenceException("企业会计规则与冻结发布来源或实际创建版本不一致");
    }
}
