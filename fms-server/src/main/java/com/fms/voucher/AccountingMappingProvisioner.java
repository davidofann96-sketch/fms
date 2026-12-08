package com.fms.voucher;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.auth.PlatformIdentityAuthorizationReader;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantService.ProvisioningContext;
import com.fms.tenant.TenantTableRouteService.MappingInitializationScope;
import com.fms.subject.AccountingSubjectResponse;
import com.fms.subject.AccountingSubjectTreeResponse;
import com.fms.subject.SubjectInitializationPlan;
import com.fms.voucher.AccountingRulePresetSources.InitializationSource;
import com.fms.voucher.AccountingRulePresetSources.MappingSource;
import com.fms.voucher.PlatformAccountingMappingDefinition.AuxiliaryTarget;
import com.fms.voucher.PlatformAccountingMappingDefinition.SubjectTarget;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 01自动建账按07已发布来源写入本企映射。 */
@Service
public class AccountingMappingProvisioner {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final SqlSessionTemplate sessions;
    private final PlatformAccountingMappingDefinition definitions;
    private final PlatformIdentityAuthorizationReader identities;

    AccountingMappingProvisioner(SqlSessionTemplate sessions, PlatformAccountingMappingDefinition definitions,
        PlatformIdentityAuthorizationReader identities) {
        this.sessions = sessions;
        this.definitions = definitions;
        this.identities = identities;
    }

    public record Origin(String sourceType, String sourceCode, String presetId, String sourceVersionNo,
                         String sourceRevision, String sourceVersionCode, String definitionSha256) { }

    public record Copy(String mappingKind, String mappingId, String mappingVersionId, String versionNo, Origin origin) { }

    private record SourceKey(String type, String id, String version) { }

    private record Plan(Origin origin, String kind, String role, long eventId, long eventVersionId,
                        LocalDate validFrom, LocalDate validTo, JsonNode definition, JsonNode source) { }
    private record Targets(int year, String sourceSubjectVersion, String enterpriseSubjectVersion,
                           Function<String, AccountingSubjectResponse> subject, String auxiliaryVersion, Set<String> enabledTypes) { }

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
        var mapper = sessions.getMapper(AccountingMappingProvisioningMapper.class);
        if (mapper.hasMappings(context)) throw mismatch();
        var targets = new Targets(context.getFrozenBusinessYear(), context.getFrozenSubjectPresetVersionCode(),
            context.getProvisionedSubjectVersionCode(), context::requireProvisionedSubject,
            context.getFrozenAuxiliaryTypePreset().version(), Set.copyOf(mapper.findEnabledTypes(context)));
        var plans = new LinkedHashMap<SourceKey, Plan>();
        for (var rule : rules) {
            for (var source : rule.mappings()) {
                collect(plans, project(targets, rule, source));
            }
        }
        var result = new ArrayList<Copy>(plans.size());
        for (var plan : plans.values()) result.add(persist(context, mapper, plan));
        return List.copyOf(result);
    }

    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public List<Copy> adoptManualMappings(MappingInitializationScope scope, SubjectInitializationPlan sourceSubjects,
        AccountingSubjectTreeResponse actualSubjects, List<InitializationSource> rules, String auxiliaryVersion) {
        return manualMappings(scope, sourceSubjects, actualSubjects, rules, auxiliaryVersion, true);
    }

    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public List<Copy> requireRuleMappings(MappingInitializationScope scope, SubjectInitializationPlan sourceSubjects,
        AccountingSubjectTreeResponse actualSubjects, List<InitializationSource> rules, String auxiliaryVersion) {
        return manualMappings(scope, sourceSubjects, actualSubjects, rules, auxiliaryVersion, false);
    }

    private List<Copy> manualMappings(MappingInitializationScope scope, SubjectInitializationPlan sourceSubjects,
        AccountingSubjectTreeResponse actualSubjects, List<InitializationSource> rules, String auxiliaryVersion, boolean write) {
        scope.requireMapperSession(sessions);
        if (sourceSubjects.year() != actualSubjects.year() || actualSubjects.versionCode().isBlank()
            || actualSubjects.subjects().isEmpty()) throw mismatch();
        var mapper = sessions.getMapper(AccountingMappingProvisioningMapper.class);
        boolean auxiliary = "AUXILIARY".equals(scope.getKind());
        var enabledTypes = auxiliary ? Set.copyOf(sql(scope, () -> mapper.findManualEnabledTypes(scope))) : Set.<String>of();
        var target = new Targets(sourceSubjects.year(), sourceSubjects.versionCode(), actualSubjects.versionCode(), code -> {
            var matches = actualSubjects.subjects().stream().filter(subject -> code.equals(subject.subjectCode())).toList();
            if (matches.size() != 1 || !code.equals(matches.getFirst().sourceTemplateCode())
                || !sourceSubjects.versionCode().equals(matches.getFirst().sourceTemplateVersion())) throw mismatch();
            return matches.getFirst();
        }, auxiliaryVersion, enabledTypes);
        var plans = new LinkedHashMap<SourceKey, Plan>();
        String sourceType = auxiliary ? "AUX_MAPPING_PRESET" : "SUBJECT_MAPPING_PRESET";
        for (var rule : rules) {
            for (var source : rule.mappings()) {
                if (sourceType.equals(source.recordType())) collect(plans, project(target, rule, source));
            }
        }
        if (!auxiliary && plans.isEmpty()) throw mismatch();
        var copies = new ArrayList<Copy>(plans.size());
        for (var plan : plans.values()) copies.add(manualCopy(scope, mapper, plan, target.year(), write));
        scope.requireMapperSession(sessions);
        return List.copyOf(copies);
    }

    private static void collect(LinkedHashMap<SourceKey, Plan> plans, Plan plan) {
        var origin = plan.origin();
        var key = new SourceKey(origin.sourceType(), origin.presetId(), origin.sourceVersionNo());
        var prior = plans.putIfAbsent(key, plan);
        if (prior != null && !prior.equals(plan)) throw mismatch();
    }

    private static Copy manualCopy(MappingInitializationScope scope, AccountingMappingProvisioningMapper mapper,
        Plan plan, int year, boolean write) {
        if (!scope.getKind().equals(plan.kind())) throw mismatch();
        var copies = sql(scope, () -> mapper.findManualCopies(scope, plan.origin(), year));
        var row = mappingRow(plan);
        if (copies.isEmpty() && write) {
            var master = new AccountingMappingProvisioningMapper.Generated();
            var version = new AccountingMappingProvisioningMapper.Generated();
            if (sql(scope, () -> mapper.insertManualMaster(scope, master)) != 1 || master.id == null || master.id <= 0
                || sql(scope, () -> mapper.insertManualVersion(scope, master.id, row, version)) != 1
                || version.id == null || version.id <= 0 || master.id.equals(version.id)) throw mismatch();
            copies = sql(scope, () -> mapper.findManualCopies(scope, plan.origin(), year));
            if (copies.size() != 1 || copies.getFirst().mappingId() != master.id
                || copies.getFirst().versionId() != version.id || copies.getFirst().versionNo() != 1) throw mismatch();
        }
        if (copies.size() != 1) throw mismatch();
        var saved = copies.getFirst();
        if (saved.mappingId() <= 0 || saved.versionId() <= 0 || saved.versionNo() <= 0 || !saved.latest() || !"ACTIVE".equals(saved.status())
            || !row.kind().equals(saved.kind()) || !Arrays.equals(row.roleKey(), saved.roleKey())
            || row.eventTypeId() != saved.eventTypeId() || row.typeVersionId() != saved.typeVersionId()
            || !row.validFrom().equals(saved.validFrom()) || !Objects.equals(row.validTo(), saved.validTo())
            || !sameJson(plan.definition(), saved.definitionJson()) || !sameJson(plan.source(), saved.sourceJson())) throw mismatch();
        return new Copy(saved.kind(), Long.toString(saved.mappingId()), Long.toString(saved.versionId()),
            Long.toString(saved.versionNo()), plan.origin());
    }

    private static <T> T sql(MappingInitializationScope scope, Supplier<T> statement) {
        scope.beforeSql();
        T result = statement.get();
        scope.afterSql();
        return result;
    }

    private Plan project(Targets targets, InitializationSource rule, MappingSource source) {
        var mapping = definitions.parseForInitialization(rule.member().scenario(), source);
        int year = targets.year();
        String role = mapping.roleKey();
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(role)
            || role.getBytes(StandardCharsets.UTF_8).length > 256) throw mismatch();
        var original = rule.definition();
        String eventId = original.path("eventTypeId").textValue();
        String eventVersionId = original.path("typeVersionId").textValue();
        LocalDate start = LocalDate.parse(original.path("validFrom").textValue());
        JsonNode end = original.path("validTo");
        LocalDate finish = end.isNull() || end.isMissingNode() ? null : LocalDate.parse(end.textValue());
        if (start.isAfter(LocalDate.of(year, 12, 31)) || finish != null && finish.isBefore(LocalDate.of(year, 1, 1))) {
            throw new TenantLifecycleFenceException("07会计映射不适用于本次财政年度");
        }
        var body = JSON.createObjectNode().put("roleKey", role).put("eventTypeId", eventId)
            .put("typeVersionId", eventVersionId).put("targetYear", year).put("validFrom", start.toString());
        if (finish == null) body.putNull("validTo"); else body.put("validTo", finish.toString());
        body.set("conditions", mapping.conditions());
        var target = body.putObject("target");
        String kind = switch (mapping.target()) {
            case SubjectTarget selected -> {
                if (selected.subjectYear() != year
                    || !selected.subjectVersionCode().equals(targets.sourceSubjectVersion())) throw mismatch();
                var scope = target.put("mode", selected.mode()).put("year", year)
                    .put("subjectVersionCode", targets.enterpriseSubjectVersion())
                    .putObject("sourceScope").put("kind", selected.sourceScopeKind());
                if (selected.disposalGainLoss() != null) {
                    var gain = targets.subject().apply(selected.disposalGainLoss().gainSubjectCode());
                    var loss = targets.subject().apply(selected.disposalGainLoss().lossSubjectCode());
                    scope.set("gainSubject", disposalSubject(gain));
                    scope.set("lossSubject", disposalSubject(loss));
                }
                yield "SUBJECT";
            }
            case AuxiliaryTarget selected -> {
                if (!selected.auxiliaryVersionNo().equals(targets.auxiliaryVersion())
                    || !targets.enabledTypes().contains(selected.dimensionCode()) || !targets.enabledTypes().contains(selected.sourceDimensionCode())) {
                    throw mismatch();
                }
                target.put("mode", "EVENT_SOURCE_VALUE").put("dimensionCode", selected.dimensionCode())
                    .put("sourceDimensionCode", selected.sourceDimensionCode());
                yield "AUXILIARY";
            }
        };
        var origin = origin(source);
        ObjectNode attribution = JSON.valueToTree(origin);
        attribution.put("owner", "PLATFORM").put("targetYear", year);
        return new Plan(origin, kind, role, Long.parseLong(eventId), Long.parseLong(eventVersionId), start, finish, body, attribution);
    }

    static Origin origin(MappingSource source) {
        return new Origin(source.recordType(), source.templateCode(), source.presetId(), source.versionNo(),
            source.sourceRevision(), source.versionCode(), source.contentSha256());
    }

    private static ObjectNode disposalSubject(com.fms.subject.AccountingSubjectResponse subject) {
        if (!subject.enabled() || !subject.leaf() || !"损益".equals(subject.category()) || subject.contentRevision() == null) {
            throw new TenantLifecycleFenceException("处置收益或损失科目在本企科目版中不是启用的损益末级");
        }
        return JSON.createObjectNode().put("subjectCode", subject.subjectCode()).put("subjectId", subject.subjectId())
            .put("stableSubjectId", subject.stableSubjectId()).put("contentRevision", subject.contentRevision());
    }

    private static AccountingMappingProvisioningMapper.MappingRow mappingRow(Plan plan) {
        return new AccountingMappingProvisioningMapper.MappingRow(plan.kind(), plan.role().getBytes(StandardCharsets.UTF_8),
            plan.eventId(), plan.eventVersionId(), plan.validFrom(), plan.validTo(), plan.definition().toString(), plan.source().toString());
    }

    private static Copy persist(ProvisioningContext context, AccountingMappingProvisioningMapper mapper, Plan plan) {
        var master = new AccountingMappingProvisioningMapper.Generated();
        var version = new AccountingMappingProvisioningMapper.Generated();
        var row = mappingRow(plan);
        if (mapper.insertMaster(context, plan.kind(), master) != 1 || master.id == null || master.id <= 0
            || mapper.insertVersion(context, master.id, row, version) != 1 || version.id == null || version.id <= 0
            || master.id.equals(version.id)) throw mismatch();
        var saved = mapper.findVersion(context, version.id);
        if (saved == null || saved.mappingId() != master.id || saved.versionId() != version.id
            || !row.kind().equals(saved.kind()) || !Arrays.equals(row.roleKey(), saved.roleKey())
            || row.eventTypeId() != saved.eventTypeId() || row.typeVersionId() != saved.typeVersionId()
            || !row.validFrom().equals(saved.validFrom()) || !Objects.equals(row.validTo(), saved.validTo())
            || !sameJson(plan.definition(), saved.definitionJson()) || !sameJson(plan.source(), saved.sourceJson())) {
            throw mismatch();
        }
        return new Copy(saved.kind(), Long.toString(saved.mappingId()), Long.toString(saved.versionId()), "1", plan.origin());
    }

    private static boolean sameJson(JsonNode expected, String actual) {
        if (actual == null) return false;
        try { return expected.equals(JSON.readTree(actual)); }
        catch (JsonProcessingException invalid) { return false; }
    }

    private static TenantLifecycleFenceException mismatch() {
        return new TenantLifecycleFenceException("企业会计映射与本次冻结来源或实际写入结果不一致");
    }
}
