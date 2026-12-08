package com.fms.voucher;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.audit.TenantBusinessAuditWriter.ActionFacts;
import com.fms.auxiliary.AuxiliaryValueNameKey;
import com.fms.common.exception.BusinessException;
import com.fms.period.AccountingPeriodMapper;
import com.fms.period.CarryForwardPresetService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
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

/** 在08已授权主事务内保存本企原规则、07权威版和采用审计。 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class PeriodCarryRuleVersionWriter {
    private static final String PURPOSE = "PERIOD_CARRY_RULE";
    private static final String SCHEMA_CODE = "V1_1_42__accounting_rule_and_mapping_versions.sql";
    private static final String SCHEMA_DIGEST = "111FBF02B6A248CF2220477FAB7DE969BE5AA582DBD33F899473F46F22447CD2";
    private static final String CAPACITY_VERSION = "1.1.42";
    private final AccountingEventTypeCatalog catalog;
    private final SqlSessionTemplate sessions;
    private final DataSource primary;
    private final ObjectMapper json;
    private final AccountingPeriodMapper periods;
    private final TenantTableRouteService routes;
    private final TenantBusinessAuditWriter audit;
    private final PeriodCarryMappingVersionWriter mappingVersions;

    public PeriodCarryRuleVersionWriter(AccountingEventTypeCatalog catalog, SqlSessionTemplate sessions,
        DataSource primary, ObjectMapper json, AccountingPeriodMapper periods, TenantTableRouteService routes,
        TenantBusinessAuditWriter audit, PeriodCarryMappingVersionWriter mappingVersions) {
        this.catalog = catalog;
        this.sessions = sessions;
        this.primary = primary;
        this.json = json;
        this.periods = periods;
        this.routes = routes;
        this.audit = audit;
        this.mappingVersions = mappingVersions;
    }

    public record Command(String requestKey, String presetId, String sourceVersionNo,
                          String expectedSourceRevision, int targetYear) { }

    /** 由掌握实际来源的领域写者提供。历史、目录或领域来源缺失时不可用默认分录或模板填齐。 */
    public record Definition(LocalDate validFrom, LocalDate validTo, int priority, JsonNode conditions,
                             JsonNode compatibility, JsonNode grouping, JsonNode accountingRuleSource,
                             JsonNode templateVersion, List<JsonNode> entryRules) { }

    public record Result(String ruleCode, long accountingRuleId, long accountingRuleVersionId,
                         JsonNode sourceSnapshot) { }

    public record NativeRule(String code, String name, String sourceScope, String targetSubjectCode,
                             String direction, String frequency, String voucherMode, boolean enabled) { }

    /** 01只认领原码、现行企业版本和冻结输入全部可反读的规则。缺证的占用按冲突处理。 */
    public Result reuseForManualInitialization(PeriodBusinessScope scope, Command command, NativeRule expected,
        CarryForwardPresetService.AdoptionSource selected, String method) {
        scope.requireManualCarryForwardInitialization();
        var mapper = mapper();
        byte[] code = nativeCode(expected.code());
        var existing = PeriodCarryRuleVersionMapper.inScope(scope, PeriodCarryRuleVersionMapper.NATIVE_READ,
            () -> mapper.readAdoptedRule(scope, code));
        if (existing == null) return null;
        if (existing.ruleId() == null || existing.ruleId() <= 0 || existing.versionId() == null || existing.versionId() <= 0) {
            throw conflict("本企业结转原码已占用，缺少可核的原采用版本");
        }
        requireSavedRule(expected, nativeCode(expected.targetSubjectCode()), existing.ruleId(), existing.versionId(), existing);
        var event = catalog.requirePeriodForwardVersion();
        var candidates = PeriodCarryRuleVersionMapper.inScope(scope, PeriodCarryRuleVersionMapper.READ,
            () -> mapper.readCurrentAdoption(scope, code, existing.ruleId(), existing.versionId(),
                event.eventTypeId(), event.typeVersionId()));
        if (candidates.size() != 1 || candidates.getFirst().source() == null) {
            throw conflict("已有结转规则的现行版本缺少同源采用证明");
        }
        var original = candidates.getFirst();
        final JsonNode receipt;
        try {
            receipt = json.readTree(original.source());
        } catch (JsonProcessingException malformed) {
            throw unavailable("已有结转规则的采用证明不可读");
        }
        var source = receipt.path("sourceSnapshot");
        var selectedRule = selected.ruleSource();
        var rule = source.path("accountingRuleSource");
        if (!expected.code().equals(receipt.path("ruleCode").textValue())
            || !Long.toString(existing.ruleId()).equals(receipt.path("ruleId").textValue())
            || !Long.toString(original.versionNo()).equals(receipt.path("ruleVersionNo").textValue())
            || !command.presetId().equals(source.path("presetId").textValue())
            || !command.sourceVersionNo().equals(source.path("sourceVersionNo").textValue())
            || !command.expectedSourceRevision().equals(source.path("sourceRevision").textValue())
            || !selected.preset().templateCode().equals(source.path("templateCode").textValue())
            || !method.equals(source.path("carryForwardMethod").textValue())
            || !json.getNodeFactory().numberNode(command.targetYear()).equals(source.path("targetYear"))
            || !selectedRule.presetId().equals(rule.path("presetId").textValue())
            || !selectedRule.versionNo().equals(rule.path("versionNo").textValue())
            || !selectedRule.sourceRevision().equals(rule.path("sourceRevision").textValue())) {
            throw conflict("已有结转规则与本次采用的确切平台来源、年度或方式不同");
        }
        var definition = selectedRule.definition();
        LocalDate from = LocalDate.parse(definition.path("validFrom").textValue());
        var end = definition.path("validTo");
        LocalDate to = end.isMissingNode() || end.isNull() ? null : LocalDate.parse(end.textValue());
        var actualMappings = mappingVersions.readExisting(scope, selectedRule, command.targetYear(), from, to);
        if (!json.valueToTree(actualMappings).equals(source.path("mappingAdoptions"))) {
            throw conflict("已有结转规则引用的企业映射与实际版本不一致");
        }
        return new Result(expected.code(), existing.ruleId(), existing.versionId(), source);
    }

    /** 原请求只按当前有权操作者和企业读取；平台后来停用或企业产生新版都不能改变该次结果。 */
    public Result replay(PeriodBusinessScope scope, Command command) {
        scope.requireCarryForwardAdoption();
        if (command == null || command.requestKey() == null || !command.requestKey().matches("[A-Za-z0-9._:-]{1,128}")
            || !positiveId(command.presetId()) || !positiveId(command.sourceVersionNo())
            || !positiveId(command.expectedSourceRevision()) || command.targetYear() < 1 || command.targetYear() > 9999) {
            throw invalid("结转模板采用请求的原键、版本或年度无效");
        }
        String actor = Long.toString(scope.getCarryForwardAdoptionActor());
        String creationOperationId = scope.getCarryForwardCreationOperationId();
        var mapper = mapper();
        var receipts = PeriodCarryRuleVersionMapper.inScope(scope, PeriodCarryRuleVersionMapper.READ,
            () -> mapper.findReceipts(scope, actor, command.requestKey(), creationOperationId));
        if (receipts.isEmpty()) return null;
        if (receipts.size() != 1) throw unavailable("原采用请求的版本记录不唯一");
        var row = receipts.getFirst();
        JsonNode stored;
        try {
            stored = json.readTree(row.source);
        } catch (JsonProcessingException ex) {
            throw unavailable("原采用请求的版本来源不可读");
        }
        if (stored == null || !actor.equals(stored.path("actorId").textValue())
            || !Long.toString(row.ruleId).equals(stored.path("ruleId").textValue())
            || row.versionNo <= 0 || !Long.toString(row.versionNo).equals(stored.path("ruleVersionNo").textValue())
            || !stored.path("sourceSnapshot").isObject() || !stored.path("command").isObject()) {
            throw unavailable("原采用请求的版本来源不完整");
        }
        if (!commandJson(command).equals(stored.get("command"))) throw conflict("同一采用请求键的输入与原提交不同");
        String code = stored.path("ruleCode").textValue();
        if (code == null || !Arrays.equals(nativeCode(code), row.code) || row.ruleId <= 0 || row.versionId <= 0) {
            throw unavailable("原采用请求与企业结转规则的身份不一致");
        }
        return new Result(code, row.ruleId, row.versionId, stored.get("sourceSnapshot"));
    }

    public Result adopt(PeriodBusinessScope scope, Command command, NativeRule nativeRule,
                        Definition definition, JsonNode sourceSnapshot, AccountingRulePresetSources.CarryForwardSource platformRule) {
        Result original = replay(scope, command);
        if (original != null) return original;
        if (sourceSnapshot == null || !sourceSnapshot.isObject()
            || !command.presetId().equals(sourceSnapshot.path("presetId").textValue())
            || !command.sourceVersionNo().equals(sourceSnapshot.path("sourceVersionNo").textValue())
            || !command.expectedSourceRevision().equals(sourceSnapshot.path("sourceRevision").textValue())
            || !sourceSnapshot.path("targetYear").isIntegralNumber()
            || !sourceSnapshot.path("targetYear").canConvertToInt()
            || command.targetYear() != sourceSnapshot.path("targetYear").intValue()) {
            throw unavailable("结转模板采用缺少确切平台来源和企业采用依据");
        }
        requireNativeRule(nativeRule);
        ObjectNode body = definitionBody(definition);
        if (platformRule == null
            || !platformRule.presetId().equals(definition.accountingRuleSource().path("presetId").textValue())
            || !platformRule.versionNo().equals(definition.accountingRuleSource().path("versionNo").textValue())) {
            throw unavailable("期间规则缺少与本次采用相同的确切平台映射来源");
        }
        var event = catalog.requirePeriodForwardVersion();
        byte[] code = nativeCode(nativeRule.code());
        byte[] target = nativeCode(nativeRule.targetSubjectCode());
        byte[] nameKey = requireName(scope, nativeRule.name(), code, false);
        String actor = Long.toString(scope.getCarryForwardAdoptionActor());
        String creationOperationId = scope.getCarryForwardCreationOperationId();
        ObjectNode receipt = json.createObjectNode().put("actorId", actor).put("ruleCode", nativeRule.code());
        if (creationOperationId != null) receipt.put("creationOperationId", creationOperationId);
        receipt.set("command", commandJson(command));
        receipt.set("accountingRuleSource", definition.accountingRuleSource());

        var mapper = mapper();
        // 企业规则引用本次同连接写入或已核同源的企业映射版本，平台ID只作为原来源证据。
        var adoptedMappings = mappingVersions.adopt(scope, platformRule, command.targetYear(),
            definition.validFrom(), definition.validTo());
        body.set("mappingVersions", json.valueToTree(adoptedMappings.stream()
            .map(PeriodCarryMappingVersionWriter.Adoption::version).toList()));
        // 解释器仍消费企业版本引用，收据另保每一条映射的真实平台来源及企业身份。
        ObjectNode savedSource = ((ObjectNode) sourceSnapshot).deepCopy();
        savedSource.put("eventTypeId", Long.toString(event.eventTypeId()));
        savedSource.put("typeVersionId", Long.toString(event.typeVersionId()));
        savedSource.set("mappingAdoptions", json.valueToTree(adoptedMappings));
        receipt.set("sourceSnapshot", savedSource);
        var master = new PeriodCarryRuleVersionMapper.Generated();
        var version = new PeriodCarryRuleVersionMapper.Generated();
        int created = PeriodCarryRuleVersionMapper.inScope(scope, PeriodCarryRuleVersionMapper.INSERT,
            () -> mapper.insertMaster(scope, PURPOSE, code, nativeRule.name(), nameKey, AuxiliaryValueNameKey.ALGORITHM_VERSION,
                CAPACITY_VERSION, master));
        if (created != 1 || master.id == null || master.id <= 0) throw unavailable("07期间规则主档写入失败");
        // 收据保存已取得的主档ID和唯一正版本号，回读同时返回这条不可变行的实际自增ID。
        receipt.put("ruleId", Long.toString(master.id)).put("ruleVersionNo", "1");
        int appended = PeriodCarryRuleVersionMapper.inScope(scope, PeriodCarryRuleVersionMapper.INSERT,
            () -> mapper.insertVersion(scope, master.id, nativeRule.name(), event.eventTypeId(), event.typeVersionId(),
                definition.validFrom(), definition.validTo(), definition.priority(), body.toString(),
                receipt.toString(), version));
        if (appended != 1 || version.id == null || version.id <= 0) throw unavailable("07期间规则正版本写入失败");
        int linked = PeriodCarryRuleVersionMapper.inScope(scope, PeriodCarryRuleVersionMapper.NATIVE_INSERT,
            () -> mapper.insertAdoptedRule(scope, code, target, nativeRule, master.id, version.id));
        if (linked != 1) throw unavailable("08结转规则副本与07版本绑定写入失败");
        var nativeSaved = PeriodCarryRuleVersionMapper.inScope(scope, PeriodCarryRuleVersionMapper.NATIVE_READ,
            () -> mapper.readAdoptedRule(scope, code));
        requireSavedRule(nativeRule, target, master.id, version.id, nativeSaved);
        if (creationOperationId == null && periods.advancePeriodObligationRevision(scope) != 1) {
            throw unavailable("期末结转义务水位写入失败");
        }
        // 以原请求回读实际自增身份，08只能绑定本主档的真实正版本；任一环节失败由原事务一起回滚。
        Result saved = replay(scope, command);
        if (saved == null || saved.accountingRuleId() != master.id || saved.accountingRuleVersionId() != version.id
            || !savedSource.equals(saved.sourceSnapshot())) {
            throw unavailable("07期间规则版本与本次采用的主档不匹配");
        }
        // 创建含原请求、组件回执及真实版本的成功审计由01在原事务统一保存。
        if (creationOperationId != null) return saved;
        var history = json.createObjectNode().put("ruleCode", saved.ruleCode()).put("ruleName", nativeRule.name())
            .put("ruleId", Long.toString(saved.accountingRuleId())).put("ruleVersionId", Long.toString(saved.accountingRuleVersionId()))
            .put("sourceScope", nativeRule.sourceScope()).put("targetSubjectCode", nativeRule.targetSubjectCode())
            .put("direction", nativeRule.direction()).put("frequency", nativeRule.frequency())
            .put("voucherMode", nativeRule.voucherMode()).put("enabled", nativeRule.enabled());
        history.set("sourcePreset", saved.sourceSnapshot());
        String action = "采用平台结转规则";
        audit.begin(routes.currentHomeBusinessAuditAppend(scope), new ActionFacts("08", action, "结转规则", saved.ruleCode(), action))
            .appendSuccess("{}", history.toString());
        return saved;
    }

    private static void requireNativeRule(NativeRule rule) {
        if (rule == null || rule.sourceScope() == null || rule.sourceScope().isBlank()
            || rule.targetSubjectCode() == null || rule.targetSubjectCode().isBlank() || rule.direction() == null
            || !Set.of("借转贷", "贷转借").contains(rule.direction()) || rule.frequency() == null
            || !Set.of("每月", "仅12月", "每年").contains(rule.frequency())
            || rule.voucherMode() != null && (rule.voucherMode().isBlank() || rule.voucherMode().length() > 16)) {
            throw invalid("结转规则副本缺少确切科目或执行方式");
        }
    }

    private static void requireSavedRule(NativeRule rule, byte[] target, Long ruleId, Long versionId,
                                         PeriodCarryRuleVersionMapper.AdoptedRule saved) {
        if (saved == null || !rule.name().equals(saved.name()) || !rule.sourceScope().equals(saved.sourceScope())
            || !Arrays.equals(target, saved.target()) || !rule.direction().equals(saved.direction())
            || !rule.frequency().equals(saved.frequency()) || !Objects.equals(rule.voucherMode(), saved.voucherMode())
            || !Integer.valueOf(rule.enabled() ? 1 : 0).equals(saved.enabled()) || !Integer.valueOf(1).equals(saved.systemPreset())
            || !ruleId.equals(saved.ruleId()) || !versionId.equals(saved.versionId())) {
            throw unavailable("回读的08规则与本次采用的07版本或字段不一致");
        }
    }

    /** 普通08新建或实际改名与模板采用在同一企业锁内检查整个期间用途，包含旧08及归档07主档。 */
    public void requireAvailableName(PeriodBusinessScope scope, String original, String existingRuleCode) {
        requireName(scope, original, existingRuleCode == null ? null : nativeCode(existingRuleCode), true);
    }

    private byte[] requireName(PeriodBusinessScope scope, String original, byte[] code, boolean nativeEdit) {
        scope.requireCarryForwardNameWrite();
        byte[] key = newNameKey(original);
        var mapper = mapper();
        // 新建表组尚未登记迁移历史，容量依据为创建能力已核实的确切目录版本。
        String installed = scope.getCarryForwardCreationOperationId() == null
            ? PeriodCarryRuleVersionMapper.inScope(scope, PeriodCarryRuleVersionMapper.SCHEMA,
                () -> mapper.installedSchema(scope, SCHEMA_CODE))
            : scope.getCarryForwardCreationTemplateDigest(SCHEMA_CODE);
        if (!SCHEMA_DIGEST.equalsIgnoreCase(installed)) throw unavailable("本企期间规则名称容量版本未完成切换");
        var names = PeriodCarryRuleVersionMapper.inScope(scope, PeriodCarryRuleVersionMapper.NATIVE_READ,
            () -> mapper.nativeNames(scope));
        for (var row : names) {
            if (nativeEdit && code != null && Arrays.equals(code, row.code)) continue;
            if (row.name == null) throw unavailable("本企现有结转规则名称缺少可核原文");
            if (Arrays.equals(code, row.code) || Arrays.equals(key, AuxiliaryValueNameKey.forStoredName(row.name))) {
                throw conflict("本企业结转规则名称或原码已占用");
            }
        }
        // 完整二进制键最终裁决；历史正版本不占名。已有07映射的08规则只能走同步修订的改名入口。
        boolean occupied = PeriodCarryRuleVersionMapper.inScope(scope, PeriodCarryRuleVersionMapper.READ,
            () -> mapper.occupiedOrUnknown(scope, code, PURPOSE, key, AuxiliaryValueNameKey.ALGORITHM_VERSION));
        if (occupied) throw conflict("期间规则已有占用、版本绑定或待核名称，不能保存该名称");
        return key;
    }

    public static byte[] newNameKey(String original) {
        if (original == null || !StandardCharsets.UTF_8.newEncoder().canEncode(original)
            || original.codePointCount(0, original.length()) > 128) throw invalid("期间规则名称须为1至128个有效Unicode码点");
        byte[] key = AuxiliaryValueNameKey.forStoredName(original);
        if (key.length == 0) throw invalid("期间规则名称不能为空");
        return key;
    }

    private ObjectNode commandJson(Command command) {
        return json.createObjectNode().put("requestKey", command.requestKey()).put("presetId", command.presetId())
            .put("sourceVersionNo", command.sourceVersionNo()).put("expectedSourceRevision", command.expectedSourceRevision())
            .put("targetYear", command.targetYear());
    }

    private ObjectNode definitionBody(Definition definition) {
        if (definition == null || !sqlDate(definition.validFrom())
            || (definition.validTo() != null && (!sqlDate(definition.validTo()) || definition.validTo().isBefore(definition.validFrom())))
            || !structured(definition.conditions()) || !structured(definition.compatibility())
            || !structured(definition.grouping()) || definition.accountingRuleSource() == null
            || !positiveId(definition.accountingRuleSource().path("presetId").textValue())
            || !positiveId(definition.accountingRuleSource().path("versionNo").textValue())
            || definition.templateVersion() == null
            || !positiveId(definition.templateVersion().path("templateId").textValue())
            || !positiveId(definition.templateVersion().path("templateVersionNo").textValue())
            || !positiveId(definition.templateVersion().path("historyId").textValue())
            || !"MAPPING".equals(definition.templateVersion().path("sourceKind").textValue())
            || definition.entryRules() == null || definition.entryRules().isEmpty()) {
            throw unavailable("缺少期间规则的适用日期、条件、兼容范围、分组、确切展示模板版或实际分录规则");
        }
        ObjectNode body = json.createObjectNode();
        body.set("conditions", definition.conditions());
        body.set("compatibility", definition.compatibility());
        body.set("grouping", definition.grouping());
        body.set("templateVersion", definition.templateVersion());
        var entries = body.putArray("entryRules");
        var orders = new HashSet<Integer>();
        for (var raw : definition.entryRules()) {
            if (!(raw instanceof ObjectNode entry) || !entry.path("order").isIntegralNumber()
                || !entry.path("order").canConvertToInt() || !orders.add(entry.path("order").intValue())
                || entry.path("order").intValue() < 1 || !hasText(entry,"grain") || !hasText(entry,"direction")
                || !hasValue(entry,"expression") || !hasValue(entry,"accountRole") || !entry.path("auxiliaryRoles").isArray()) {
                throw unavailable("期间规则缺少有序的分录粒度、方向、金额表达式或科目辅助角色");
            }
            // 企业副本首次分配自身的稳定键，保留平台分录原键以便追溯；原请求重放不再次分配。
            ObjectNode copy = entry.deepCopy();
            if (entry.has("entryRuleKey")) {
                String sourceKey = entry.path("entryRuleKey").textValue();
                if (sourceKey == null || !sourceKey.matches("[0-9a-f]{32}")) throw unavailable("平台原分录规则键无效");
                copy.put("sourceEntryRuleKey", sourceKey);
            }
            entries.add(copy.put("entryRuleKey", UUID.randomUUID().toString().replace("-", "")));
        }
        return body;
    }

    private static boolean structured(JsonNode value) {
        return value != null && value.isContainerNode();
    }

    private static boolean sqlDate(LocalDate value) {
        return value != null && value.getYear() >= 1000 && value.getYear() <= 9999;
    }

    private static boolean hasText(JsonNode node, String field) {
        return node.path(field).isTextual() && !node.get(field).textValue().isBlank();
    }

    private static boolean hasValue(JsonNode node, String field) {
        return hasText(node, field) || (node.path(field).isObject() && !node.get(field).isEmpty());
    }

    private static byte[] nativeCode(String original) {
        if (original == null || original.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(original)) {
            throw invalid("结转规则原码不是有效UTF-8标识");
        }
        byte[] bytes = original.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 256) throw invalid("结转规则原码超过企业表支持的长度");
        return bytes;
    }

    private static boolean positiveId(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,18}")) return false;
        try { return Long.parseLong(value) > 0; } catch (NumberFormatException overflow) { return false; }
    }

    private PeriodCarryRuleVersionMapper mapper() {
        var env = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !(TransactionSynchronizationManager.getResource(primary) instanceof ConnectionHolder holder)
            || env == null || env.getDataSource() != primary || !(env.getTransactionFactory() instanceof SpringManagedTransactionFactory)
            || sessions.getExecutorType() != ExecutorType.SIMPLE || sessions.getConnection() != holder.getConnection()) {
            throw unavailable("结转规则须使用原企业主库事务");
        }
        return sessions.getMapper(PeriodCarryRuleVersionMapper.class);
    }

    private static BusinessException conflict(String message) {
        return new BusinessException(409, message, HttpStatus.CONFLICT);
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(400, message, HttpStatus.BAD_REQUEST);
    }

    private static TenantLifecycleFenceException unavailable(String message) {
        return new TenantLifecycleFenceException(message);
    }
}
