package com.fms.auxiliary;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.auth.PlatformIdentityAuthorizationReader;
import com.fms.auth.PlatformIdentityAuthorizationReader.PlatformManagementActor;
import com.fms.common.exception.BusinessException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuxiliaryRuleTemplateService {
    private static final ObjectMapper JSON = new ObjectMapper(
        JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Set<String> DEFINITION_FIELDS = Set.of(
        "name", "subjectRef", "dimensions", "applicableBusinesses", "description");
    private static final Set<String> SOURCE_FIELDS = Set.of("sourceYear", "sourceVersionCode", "scopeKind", "scopeRef");
    private static final Set<String> DIMENSION_FIELDS = Set.of("dimCode", "required", "multiValue");
    private static final Set<String> BUSINESS_CODES = Set.of("期初", "凭证");
    private static final Set<String> BANK_CUSTOM_DIMENSIONS = Set.of("CUSTOM1", "CUSTOM2", "CUSTOM3");
    private static final List<String> DIM_CODES = AuxiliaryTypeRecord.defaults(null).stream()
        .map(AuxiliaryTypeRecord::dimCode).toList();
    private static final String AUDIT_NAMESPACE = "auxiliary.rule-template.platform.v1";

    private final PlatformIdentityAuthorizationReader identities;
    private final DataSource primary;
    private final SqlSessionTemplate sessions;

    public AuxiliaryRuleTemplateService(PlatformIdentityAuthorizationReader identities, DataSource primary,
        SqlSessionTemplate sessions) {
        this.identities = identities;
        this.primary = primary;
        this.sessions = sessions;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<ObjectNode> list() {
        var mapper = mapper();
        identities.requireCurrentAuxiliaryRuleTemplateActor();
        return mapper.list().stream().map(AuxiliaryRuleTemplateService::snapshot).toList();
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public ObjectNode version(String templateId, String versionNo) {
        var mapper = mapper();
        identities.requireCurrentAuxiliaryRuleTemplateActor();
        long id = positiveDecimal(templateId);
        var row = mapper.version(id, positiveDecimal(versionNo));
        if (row == null) throw new BusinessException(4002, "平台辅助规则模板版本不存在", HttpStatus.NOT_FOUND);
        var current = mapper.current(id);
        if (current == null) throw unavailable();
        return snapshot(row).put("versionRevision", row.versionRevision().toString())
            .put("currentVersionNo", current.versionNo().toString());
    }

    List<ObjectNode> listEnabled() {
        return mapper().listEnabled().stream().map(AuxiliaryRuleTemplateService::snapshot)
            .filter(AuxiliaryRuleTemplateService::hasRequiredBankDepositDimensions).toList();
    }

    ObjectNode currentEnabled(AuxiliaryRuleTemplateApplication.Item item, boolean lock) {
        var mapper = mapper();
        var row = lock ? lockCurrent(mapper, item.templateId()) : mapper.current(item.templateId());
        if (row == null || !Integer.valueOf(1).equals(row.enabled()) || !item.version().equals(row.version())
            || item.versionNo() != null && !item.versionNo().equals(row.versionNo())
            || !Long.valueOf(item.expectedRevision()).equals(row.revision())) {
            throw new BusinessException(52033, "辅助规则模板已变化或不可引用，请重新读取", HttpStatus.CONFLICT);
        }
        ObjectNode current = snapshot(row);
        requireBankDepositDimensions(current);
        requirePublishedSource(mapper, current.path("subjectRef"), lock);
        return current;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ObjectNode create(byte[] body) {
        var mapper = mapper();
        var actor = identities.requireCurrentAuxiliaryRuleTemplateActor();
        ObjectNode request = request(body, false);
        ObjectNode definition = JSON.createObjectNode();
        copyDefinition(request, definition);
        validateDefinition(definition);
        String version = code(request.path("version"), 64);
        boolean enabled = flag(request.path("enabled"));
        requireBankDepositDimensions(definition);
        requirePublishedSource(mapper, definition.path("subjectRef"), true);
        long id = allocateId();
        byte[] templateCode = ("AUX-RULE-" + id).getBytes(StandardCharsets.US_ASCII);
        var row = new AuxiliaryRuleTemplateMapper.Row(id, templateCode, version, 1L, enabled ? 1 : 0,
            definition.toString(), 1L, 1L, true);
        if (mapper.insertMain(row) != 1 || mapper.append(row) != 1) throw unavailable();
        ObjectNode saved = snapshot(mapper.current(id));
        if (!snapshot(row).equals(saved)) throw unavailable();
        appendAudit(mapper, actor, row, null, saved);
        return saved;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ObjectNode update(String templateId, byte[] body) {
        var mapper = mapper();
        var actor = identities.requireCurrentAuxiliaryRuleTemplateActor();
        long id = positiveDecimal(templateId);
        ObjectNode request = request(body, true);
        long expected = positiveDecimal(request.path("expectedRevision").textValue());
        var current = lockCurrent(mapper, id);
        if (current == null) throw new BusinessException(4002, "平台辅助规则模板不存在", HttpStatus.NOT_FOUND);
        ObjectNode before = snapshot(current);
        if (expected != current.revision()) {
            throw new BusinessException(52033, "平台辅助规则模板已变化，请重新读取", HttpStatus.CONFLICT);
        }

        ObjectNode definition = readDefinition(current.definition());
        copyDefinition(request, definition);
        validateDefinition(definition);
        String version = request.has("version") ? code(request.path("version"), 64) : current.version();
        boolean enabled = request.has("enabled") ? flag(request.path("enabled")) : current.enabled() == 1;
        boolean actualBodyChange = !readDefinition(current.definition()).equals(definition) || !version.equals(current.version());
        if (!actualBodyChange && enabled == (current.enabled() == 1)) return before;
        if (expected == Long.MAX_VALUE) throw unavailable();
        if (enabled) requireBankDepositDimensions(definition);
        if (enabled || !definition.path("subjectRef").equals(before.path("subjectRef"))) {
            requirePublishedSource(mapper, definition.path("subjectRef"), true);
        }
        if (actualBodyChange && current.versionNo() == Long.MAX_VALUE) throw unavailable();
        var next = new AuxiliaryRuleTemplateMapper.Row(id, current.code(), version, expected + 1,
            enabled ? 1 : 0, definition.toString(), actualBodyChange ? current.versionNo() + 1 : current.versionNo(),
            actualBodyChange ? expected + 1 : current.versionRevision(), true);
        // 旧单行正文仍是真实首版。升级为主档时保留该行，之后只有新内容才追加正文。
        if ((current.anchored() ? mapper.updateMain(next, expected) : mapper.insertMain(next)) != 1
            || actualBodyChange && mapper.append(next) != 1) throw unavailable();
        ObjectNode saved = snapshot(mapper.current(id));
        if (!snapshot(next).equals(saved)) throw unavailable();
        appendAudit(mapper, actor, next, before, saved);
        return saved;
    }

    private static AuxiliaryRuleTemplateMapper.Row lockCurrent(AuxiliaryRuleTemplateMapper mapper, long id) {
        var identity = mapper.lockIdentity(id);
        if (identity.isEmpty()) return null;
        var current = mapper.current(id);
        if (current == null) throw unavailable();
        snapshot(current);
        return current;
    }

    private AuxiliaryRuleTemplateMapper mapper() {
        if (!AuxiliaryPresetVersionService.hasPrimaryTransaction(primary, sessions)) throw unavailable();
        return sessions.getMapper(AuxiliaryRuleTemplateMapper.class);
    }

    private long allocateId() {
        var id = sessions.getMapper(AuxiliaryPresetVersionMapper.class).allocateAuditId();
        if (id == null || id.signum() <= 0 || id.bitLength() > 63) throw unavailable();
        return id.longValueExact();
    }

    private void appendAudit(AuxiliaryRuleTemplateMapper mapper, PlatformManagementActor actor,
        AuxiliaryRuleTemplateMapper.Row row, ObjectNode before, ObjectNode after) {
        var shared = sessions.getMapper(AuxiliaryPresetVersionMapper.class);
        if (!List.of(1).equals(shared.lockAuditGuard())) throw unavailable();
        String key = row.id() + ":" + row.revision();
        var identity = new AuditEventIdentity(AUDIT_NAMESPACE, key, null);
        String action = before == null ? "平台辅助规则模板新增" : "平台辅助规则模板维护";
        var audit = new AuxiliaryRuleTemplateMapper.Audit(allocateId(), actor.userId(),
            actor.username().getBytes(StandardCharsets.UTF_8), actor.realName(), actor.clientIp(), action, row.code(),
            before == null ? null : before.toString(), after.toString(), AUDIT_NAMESPACE.getBytes(StandardCharsets.US_ASCII),
            key.getBytes(StandardCharsets.US_ASCII), identity.candidateHash("PLATFORM", "1"));
        if (mapper.auditExists(audit) || mapper.appendAudit(audit) != 1) throw unavailable();
    }

    private static ObjectNode request(byte[] body, boolean editing) {
        try {
            if (body == null || !(JSON.readTree(body) instanceof ObjectNode request)) throw invalid();
            var fields = request.fieldNames();
            while (fields.hasNext()) {
                String field = fields.next();
                if (!DEFINITION_FIELDS.contains(field) && !"version".equals(field) && !"enabled".equals(field)
                    && !(editing && "expectedRevision".equals(field))) throw invalid();
            }
            if (editing && request.size() < 2) throw invalid();
            return request;
        } catch (IOException malformed) {
            throw invalid();
        }
    }

    private static void copyDefinition(ObjectNode request, ObjectNode target) {
        for (String field : DEFINITION_FIELDS) {
            if (request.has(field)) target.set(field, request.get(field));
        }
    }

    static void validateDefinition(ObjectNode definition) {
        AuxiliaryNameKey.forNewRuleName(definition.path("name").textValue());
        JsonNode description = definition.path("description");
        if (!description.isTextual() || !StandardCharsets.UTF_8.newEncoder().canEncode(description.textValue())) throw invalid();

        JsonNode source = definition.path("subjectRef");
        requireFields(source, SOURCE_FIELDS);
        JsonNode year = source.path("sourceYear");
        if (!year.isIntegralNumber() || !year.canConvertToInt() || year.intValue() < 1 || year.intValue() > 9999) throw invalid();
        code(source.path("sourceVersionCode"), 64);
        String kind = code(source.path("scopeKind"), 8);
        if (!"SUBJECT".equals(kind) && !"CATEGORY".equals(kind)) throw invalid();
        code(source.path("scopeRef"), "CATEGORY".equals(kind) ? 24 : 64);

        JsonNode dimensions = definition.path("dimensions");
        if (!dimensions.isArray() || dimensions.isEmpty() || dimensions.size() > DIM_CODES.size()) throw invalid();
        var seenDimensions = new HashSet<String>();
        for (JsonNode dimension : dimensions) {
            requireFields(dimension, DIMENSION_FIELDS);
            String dim = dimension.path("dimCode").textValue();
            if (!DIM_CODES.contains(dim) || !seenDimensions.add(dim)) throw invalid();
            flag(dimension.path("required"));
            flag(dimension.path("multiValue"));
        }

        JsonNode businesses = definition.path("applicableBusinesses");
        if (!businesses.isArray() || businesses.isEmpty() || businesses.size() > BUSINESS_CODES.size()) throw invalid();
        var seenBusinesses = new HashSet<String>();
        for (JsonNode business : businesses) {
            if (!business.isTextual() || !BUSINESS_CODES.contains(business.textValue())
                || !seenBusinesses.add(business.textValue())) throw invalid();
        }
    }

    private static void requireFields(JsonNode value, Set<String> fields) {
        if (!value.isObject() || value.size() != fields.size() || !fields.stream().allMatch(value::has)) throw invalid();
    }

    private static void requireBankDepositDimensions(JsonNode definition) {
        if (!hasRequiredBankDepositDimensions(definition)) {
            throw new BusinessException(4002, "银行存款模板请选择项目和一项自定义维度，两项均须设为选填单值",
                HttpStatus.BAD_REQUEST);
        }
    }

    private static boolean hasRequiredBankDepositDimensions(JsonNode definition) {
        if (!isBankDepositTemplate(definition)) return true;
        // 两个准则的银行存款模板共用此约束。按实际选中的稳定码保存，企业显示名可另行维护。
        JsonNode dimensions = definition.path("dimensions");
        if (dimensions.size() != 2) return false;
        boolean project = false;
        boolean custom = false;
        for (JsonNode dimension : dimensions) {
            String code = dimension.path("dimCode").textValue();
            project |= "PROJECT".equals(code);
            custom |= BANK_CUSTOM_DIMENSIONS.contains(code);
            if (dimension.path("required").booleanValue() || dimension.path("multiValue").booleanValue()) {
                return false;
            }
        }
        return project && custom;
    }

    private static boolean isBankDepositTemplate(JsonNode definition) {
        JsonNode source = definition.path("subjectRef");
        return "SUBJECT".equals(source.path("scopeKind").textValue())
            && "1002".equals(source.path("scopeRef").textValue());
    }

    private static void requirePublishedSource(AuxiliaryRuleTemplateMapper mapper, JsonNode source, boolean lock) {
        int year = source.path("sourceYear").intValue();
        String version = source.path("sourceVersionCode").textValue();
        boolean category = "CATEGORY".equals(source.path("scopeKind").textValue());
        if (!"已发布".equals(mapper.findSourceStatus(year, version, lock))
            || mapper.findSourceScope(year, version, category, source.path("scopeRef").textValue(), lock) == null) {
            throw new BusinessException(4002, "科目来源必须匹配已发布版本中的科目或类别", HttpStatus.BAD_REQUEST);
        }
    }

    private static String code(JsonNode node, int max) {
        String value = node.textValue();
        if (value == null || value.isBlank() || !value.strip().equals(value) || value.codePointCount(0, value.length()) > max
            || !StandardCharsets.UTF_8.newEncoder().canEncode(value) || value.codePoints().anyMatch(Character::isISOControl)) {
            throw invalid();
        }
        return value;
    }

    private static boolean flag(JsonNode node) {
        if (!node.isBoolean()) throw invalid();
        return node.booleanValue();
    }

    private static long positiveDecimal(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,18}")) throw invalid();
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException outOfRange) {
            throw invalid();
        }
    }

    private static ObjectNode readDefinition(String raw) {
        try {
            if (raw == null || !(JSON.readTree(raw) instanceof ObjectNode result)) throw unavailable();
            requireFields(result, DEFINITION_FIELDS);
            validateDefinition(result);
            return result;
        } catch (IOException | BusinessException malformed) {
            throw unavailable();
        }
    }

    private static ObjectNode snapshot(AuxiliaryRuleTemplateMapper.Row row) {
        if (row == null || row.id() == null || row.id() < 1 || row.code() == null
            || row.revision() == null || row.revision() < 1 || row.version() == null || row.version().isBlank()
            || row.enabled() == null || row.enabled() != 0 && row.enabled() != 1 || row.anchored() == null
            || row.versionNo() == null || row.versionNo() < 1 || row.versionRevision() == null
            || row.versionRevision() < row.versionNo() || row.versionRevision() > row.revision()) throw unavailable();
        String templateCode = new String(row.code(), StandardCharsets.UTF_8);
        if (!java.util.Arrays.equals(row.code(), templateCode.getBytes(StandardCharsets.UTF_8)) || templateCode.isBlank()) {
            throw unavailable();
        }
        return readDefinition(row.definition()).put("templateId", row.id().toString()).put("templateCode", templateCode)
            .put("version", row.version()).put("versionNo", row.versionNo().toString())
            .put("revision", row.revision().toString()).put("enabled", row.enabled() == 1);
    }

    static BusinessException invalid() {
        return new BusinessException(4002, "平台辅助规则模板的请求字段无效", HttpStatus.BAD_REQUEST);
    }

    private static BusinessException unavailable() {
        return new BusinessException(1090, "平台辅助规则模板或审计不可用", HttpStatus.SERVICE_UNAVAILABLE);
    }
}
