package com.fms.voucher;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import com.fms.voucher.AccountingRulePresetSources.CarryForwardSource;
import com.fms.voucher.AccountingRulePresetSources.MappingSource;
import com.fms.voucher.PeriodCarryMappingVersionMapper.AdoptedMapping;
import com.fms.voucher.PlatformAccountingMappingDefinition.AuxiliaryTarget;
import com.fms.voucher.PlatformAccountingMappingDefinition.SubjectTarget;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 在08采用事务中保存实际本企目标，供07按其所在企业的不可变版本继续执行。 */
@Service
class PeriodCarryMappingVersionWriter {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final SqlSessionTemplate sessions;
    private final DataSource primary;
    private final PlatformAccountingMappingDefinition definitions;
    private final PeriodCarryMappingSubjectSource subjects;
    private final AccountingEventTypeCatalog events;

    PeriodCarryMappingVersionWriter(SqlSessionTemplate sessions, DataSource primary,
        PlatformAccountingMappingDefinition definitions, PeriodCarryMappingSubjectSource subjects,
        AccountingEventTypeCatalog events) {
        this.sessions = sessions;
        this.primary = primary;
        this.definitions = definitions;
        this.subjects = subjects;
        this.events = events;
    }

    record Version(String mappingKind, String mappingId, String mappingVersionId, String versionNo) { }

    /** 保留企业版本和该行实际写入时的来源修订，供规则采用回执追溯。 */
    record Adoption(Version version, String recordType, String presetId, String sourceVersionNo,
                    String sourceRevision, String definitionSha256) { }

    List<Adoption> adopt(PeriodBusinessScope scope, CarryForwardSource source, int targetYear,
                        LocalDate validFrom, LocalDate validTo) {
        return resolve(scope, source, targetYear, validFrom, validTo, false);
    }

    List<Adoption> readExisting(PeriodBusinessScope scope, CarryForwardSource source, int targetYear,
                               LocalDate validFrom, LocalDate validTo) {
        scope.requireManualCarryForwardInitialization();
        return resolve(scope, source, targetYear, validFrom, validTo, true);
    }

    private List<Adoption> resolve(PeriodBusinessScope scope, CarryForwardSource source, int targetYear,
        LocalDate validFrom, LocalDate validTo, boolean existingOnly) {
        scope.requireCarryForwardAdoption();
        var mapper = mapper();
        if (source == null || source.mappings().isEmpty() || validFrom == null
            || validTo != null && validTo.isBefore(validFrom)) throw invalid("确切平台映射或适用日期缺失");
        var selector = source.definition().path("compatibility");
        String kindCode = selector.path("ruleType").asText("");
        var requiredCodes = new ArrayList<String>();
        requiredCodes.add(selector.path("targetAccount").textValue());
        String profitLossDirection = switch (kindCode) {
            case "income" -> "贷";
            case "expense" -> "借";
            case "profit" -> {
                requiredCodes.add(selector.path("sourceAccount").textValue());
                yield null;
            }
            default -> throw invalid("平台规则缺少已确认的期间结转用途");
        };
        var catalog = subjects.read(scope, targetYear, requiredCodes, profitLossDirection);
        var event = events.requirePeriodForwardVersion();
        var result = new ArrayList<Adoption>();
        for (var reference : source.mappings()) {
            var definition = definitions.parse(reference.recordType(), reference.definition());
            if (!definition.standard().name().equals(selector.path("accountingStandard").textValue())) {
                throw invalid("映射与规则的会计准则不一致");
            }
            byte[] roleKey = definition.roleKey().getBytes(StandardCharsets.UTF_8);
            if (!StandardCharsets.UTF_8.newEncoder().canEncode(definition.roleKey()) || roleKey.length > 256) {
                throw invalid("稳定角色码超出企业映射的字节范围");
            }
            String kind;
            ObjectNode target;
            switch (definition.target()) {
                case SubjectTarget selected -> {
                    kind = "SUBJECT";
                    target = subjectTarget(catalog, selected, selector);
                    if ("profit".equals(kindCode) && "FIXED_SUBJECT".equals(selected.mode())
                        && !subjects.isProfitDistributionTarget(scope, catalog,
                            PlatformAccountingMappingDefinition.distributionRoot(definition.standard()), selected.subjectCode())) {
                        throw invalid("本企分配科目不在所选准则的利润分配科目树内");
                    }
                }
                case AuxiliaryTarget selected -> {
                    kind = "AUXILIARY";
                    target = auxiliaryTarget(scope, mapper, selected);
                }
            }
            var body = JSON.createObjectNode().put("roleKey", definition.roleKey())
                .put("eventTypeId", Long.toString(event.eventTypeId())).put("typeVersionId", Long.toString(event.typeVersionId()))
                .put("validFrom", validFrom.toString()).put("targetYear", targetYear);
            if (validTo == null) body.putNull("validTo");
            else body.put("validTo", validTo.toString());
            body.set("conditions", definition.conditions());
            body.set("target", target);
            result.add(persist(scope, mapper, reference, targetYear, kind, roleKey, body, event, validFrom, validTo, existingOnly));
        }
        return List.copyOf(result);
    }

    private static ObjectNode subjectTarget(PeriodCarryMappingSubjectSource.SubjectCatalog catalog, SubjectTarget mapping,
                                            JsonNode rule) {
        var result = JSON.createObjectNode().put("mode", mapping.mode()).put("year", catalog.targetYear())
            .put("subjectVersionCode", catalog.versionCode());
        if ("FIXED_SUBJECT".equals(mapping.mode())) {
            if (!mapping.subjectCode().equals(rule.path("targetAccount").textValue())) {
                throw invalid("固定对方科目与本次结转规则目标不一致");
            }
            result.set("subject", subjectIdentity(requireSubject(catalog, mapping.subjectCode())));
            return result;
        }
        if ("EXACT_SUBJECT".equals(mapping.sourceScopeKind())) {
            if (!mapping.sourceScopeSubjectCode().equals(rule.path("sourceAccount").textValue())) {
                throw invalid("确切来源科目与本次结转规则不一致");
            }
            result.put("sourceScopeKind", mapping.sourceScopeKind())
                .set("subject", subjectIdentity(requireSubject(catalog, mapping.sourceScopeSubjectCode())));
            return result;
        }
        // 损益范围冻结同版所有适用末级的原身份。07执行仍须以真实冻结分录取得同一科目。
        String sourceDirection = "expense".equals(rule.path("ruleType").textValue()) ? "借" : "贷";
        var eligible = catalog.subjects().stream().filter(row -> "损益".equals(row.category())
            && sourceDirection.equals(row.direction())).toList();
        if (eligible.isEmpty()) throw invalid("目标年度科目版本没有适用方向的启用末级损益科目");
        var rows = result.put("sourceScopeKind", "PROFIT_LOSS_CATEGORY").putArray("subjects");
        eligible.forEach(subject -> rows.add(subjectIdentity(subject)));
        return result;
    }

    private static PeriodCarryMappingSubjectSource.Subject requireSubject(
            PeriodCarryMappingSubjectSource.SubjectCatalog catalog, String code) {
        var matches = catalog.subjects().stream().filter(row -> code.equals(row.subjectCode())).toList();
        if (matches.size() != 1) throw invalid("目标年度缺少唯一的启用末级科目：" + code);
        return matches.getFirst();
    }

    private static ObjectNode subjectIdentity(PeriodCarryMappingSubjectSource.Subject subject) {
        return JSON.createObjectNode().put("subjectCode", subject.subjectCode())
            .put("subjectId", Long.toString(subject.subjectId())).put("stableSubjectId", Long.toString(subject.stableSubjectId()))
            .put("contentRevision", Long.toString(subject.contentRevision()));
    }

    private static ObjectNode auxiliaryTarget(PeriodBusinessScope scope, PeriodCarryMappingVersionMapper mapper,
                                              AuxiliaryTarget mapping) {
        var codes = Stream.of(mapping.dimensionCode(), mapping.sourceDimensionCode()).distinct().sorted().toList();
        if (!codes.equals(mapper.findEnabledAuxiliaryTypes(scope, codes))) throw invalid("本企辅助映射的来源或目标维度未启用");
        // 采用时绑定本企稳定维度，实际值须随冻结来源组合解释，不能把平台合成样例当作企业值。
        return JSON.createObjectNode().put("mode", "EVENT_SOURCE_VALUE")
            .put("dimensionCode", mapping.dimensionCode()).put("sourceDimensionCode", mapping.sourceDimensionCode());
    }

    private static Adoption persist(PeriodBusinessScope scope, PeriodCarryMappingVersionMapper mapper, MappingSource source,
        int targetYear, String kind, byte[] role, ObjectNode body, AccountingEventTypeCatalog.PeriodForwardVersion event,
        LocalDate validFrom, LocalDate validTo, boolean existingOnly) {
        String digest = AccountingRulePresetSources.trialDefinitionDigest(source.definition());
        var existing = candidates(scope, mapper, source, kind, targetYear);
        if (!existing.isEmpty()) return requireVersion(existing, source, kind, body, digest);
        // 复用原规则只核验它已经引用的企业映射，缺失时不能在读回路径补一条新版本。
        if (existingOnly) throw invalid("原结转规则采用的企业映射缺失或已失效");
        if ("AUXILIARY".equals(kind)) scope.requireNewCarryForwardAuxiliaryMapping();
        var master = new PeriodCarryMappingVersionMapper.Generated();
        var version = new PeriodCarryMappingVersionMapper.Generated();
        var attribution = JSON.createObjectNode().put("owner", "PLATFORM").put("sourceType", source.recordType())
            .put("presetId", source.presetId()).put("sourceVersionNo", source.versionNo())
            .put("sourceRevision", source.sourceRevision()).put("targetYear", targetYear).put("definitionSha256", digest);
        if (mapper.insertMaster(scope, kind, master) != 1 || master.id == null || master.id <= 0
            || mapper.insertVersion(scope, master.id, kind, role, event.eventTypeId(), event.typeVersionId(), validFrom,
                validTo, body.toString(), attribution.toString(), version) != 1 || version.id == null || version.id <= 0) {
            throw unavailable("企业映射或实际版本写入失败");
        }
        // 同一企业排他锁内回读实际自增身份和完整正文。任何不一致使父级采用一起回滚。
        var saved = requireVersion(candidates(scope, mapper, source, kind, targetYear), source, kind, body, digest);
        if (!master.id.toString().equals(saved.version().mappingId()) || !version.id.toString().equals(saved.version().mappingVersionId())
            || !source.sourceRevision().equals(saved.sourceRevision())) {
            throw unavailable("企业映射回读与本次写入身份不一致");
        }
        return saved;
    }

    private static List<AdoptedMapping> candidates(PeriodBusinessScope scope, PeriodCarryMappingVersionMapper mapper,
                                                    MappingSource source, String kind, int year) {
        return mapper.findActive(scope, kind, source.recordType(), source.presetId(), source.versionNo(), year);
    }

    private static Adoption requireVersion(List<AdoptedMapping> rows, MappingSource expected, String kind,
        JsonNode definition, String digest) {
        if (rows.size() != 1) throw unavailable("已采用的企业映射来源不唯一");
        var row = rows.getFirst();
        if (row.mappingId() <= 0 || row.versionId() <= 0 || row.versionNo() <= 0
            || row.sourceJson() == null || row.definitionJson() == null) throw unavailable("已采用映射身份不完整");
        // 运行按版本列定位候选，JSON 一致时也要核对这些实际列，避免复用无法命中的映射。
        if (!Arrays.equals(row.roleKey(), definition.path("roleKey").textValue().getBytes(StandardCharsets.UTF_8))
            || !Objects.equals(Objects.toString(row.eventTypeId(), null), definition.path("eventTypeId").textValue())
            || !Objects.equals(Objects.toString(row.typeVersionId(), null), definition.path("typeVersionId").textValue())
            || !Objects.equals(Objects.toString(row.validFrom(), null), definition.path("validFrom").textValue())
            || !Objects.equals(Objects.toString(row.validTo(), null), definition.path("validTo").textValue())) {
            throw invalid("已有同源映射的实际角色、事件版本或适用日期与本次定义不一致");
        }
        try {
            var source = JSON.readTree(row.sourceJson());
            String revision = source == null ? null : source.path("sourceRevision").textValue();
            if (source == null || !source.isObject() || !"PLATFORM".equals(source.path("owner").textValue())
                || !expected.recordType().equals(source.path("sourceType").textValue())
                || !expected.presetId().equals(source.path("presetId").textValue())
                || !expected.versionNo().equals(source.path("sourceVersionNo").textValue())
                || revision == null || !revision.matches("[1-9][0-9]{0,18}")
                || !digest.equals(source.path("definitionSha256").textValue())
                || !definition.equals(JSON.readTree(row.definitionJson()))) {
                throw invalid("已有同源映射和本次企业目标不一致");
            }
            var version = new Version(kind, Long.toString(row.mappingId()), Long.toString(row.versionId()),
                Long.toString(row.versionNo()));
            return new Adoption(version, expected.recordType(), expected.presetId(), expected.versionNo(), revision, digest);
        } catch (JsonProcessingException malformed) {
            throw unavailable("已采用的企业映射正文不可读");
        }
    }

    private PeriodCarryMappingVersionMapper mapper() {
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
            || !Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(), Connection.TRANSACTION_READ_COMMITTED)
            || !(TransactionSynchronizationManager.getResource(primary) instanceof ConnectionHolder holder)
            || environment == null || environment.getDataSource() != primary
            || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)
            || sessions.getExecutorType() != ExecutorType.SIMPLE || sessions.getConnection() != holder.getConnection()) {
            throw unavailable("企业映射采用未绑定调用方的主库事务");
        }
        return sessions.getMapper(PeriodCarryMappingVersionMapper.class);
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(52033, message, HttpStatus.CONFLICT);
    }

    private static BusinessException unavailable(String message) {
        return new BusinessException(1090, message, HttpStatus.SERVICE_UNAVAILABLE);
    }
}
