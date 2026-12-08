package com.fms.auxiliary;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantLifecycleFenceException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;

/** 只在已核原来源的审计快照中解码；对外投影只接受完整原目标集。 */
final class AuxiliaryRuleOperationReceipt {
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
        DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private static final Set<String> FIELDS = Set.of("formatVersion", "action", "operationId", "requestSha256",
        "status", "targets", "originalState", "result", "businessAuditIds", "ruleChangeIds");
    private static final Set<String> TEMPLATE_APPLY_RESULT_FIELDS = Set.of(
        "inputCount", "successCount", "failedCount", "unknownCount", "items");
    private static final Set<String> TEMPLATE_APPLY_ITEM_FIELDS = Set.of(
        "rowNumber", "id", "templateId", "templateCode", "version", "revision", "changed", "status",
        "expectedState", "sourceSnapshot");
    private static final Set<String> TEMPLATE_DEFINITION_FIELDS = Set.of(
        "name", "subjectRef", "dimensions", "applicableBusinesses", "description");
    private static final Set<String> TEMPLATE_SNAPSHOT_FIELDS = Set.of(
        "templateId", "templateCode", "version", "revision", "enabled", "name", "subjectRef", "dimensions",
        "applicableBusinesses", "description", "referencedByUserId", "referencedAt");
    private final ObjectNode snapshot;

    private AuxiliaryRuleOperationReceipt(ObjectNode snapshot) { this.snapshot = snapshot; }

    /** 使用绑定DTO之前的完整业务JSON，保留显式NULL、缺省字段、原字符串及数组顺序。 */
    static String requestDigest(AuxiliaryRuleOperationReceipts.Action action, ObjectNode request) {
        if (action == null || request == null) throw new IllegalArgumentException("辅助规则请求载荷缺失");
        ArrayNode input = JSON.createArrayNode().add(action.name());
        input.add(canonicalJson(request));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(input)));
        } catch (JsonProcessingException | NoSuchAlgorithmException invalid) {
            throw new IllegalStateException("辅助规则原请求摘要不能生成", invalid);
        }
    }

    static JsonNode canonicalJson(JsonNode node) {
        if (node.isArray()) {
            var result = JSON.createArrayNode();
            node.forEach(item -> result.add(canonicalJson(item)));
            return result;
        }
        if (node.isObject()) {
            List<String> names = new ArrayList<>();
            node.fieldNames().forEachRemaining(names::add);
            names.sort(String::compareTo);
            var result = JSON.createObjectNode();
            for (String name : names) {
                requireUnicode(name);
                result.set(name, canonicalJson(node.get(name)));
            }
            return result;
        }
        if (node.isTextual()) requireUnicode(node.textValue());
        else if (!(node.isNull() || node.isNumber() || node.isBoolean())) {
            throw new IllegalArgumentException("辅助规则请求不是业务JSON");
        }
        return node;
    }

    private static void requireUnicode(String text) {
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(text)) throw new IllegalArgumentException("辅助规则请求含无效字符");
    }

    static AuxiliaryRuleOperationReceipt of(AuxiliaryRuleOperationReceipts.Source source, String requestSha256,
        boolean changed, ArrayNode targets, JsonNode originalState, ObjectNode result, List<Long> businessAuditIds,
        List<Long> ruleChangeIds) {
        var snapshot = JSON.createObjectNode();
        snapshot.put("formatVersion", 1).put("action", source.action().name()).put("operationId", source.operationId())
            .put("requestSha256", requestSha256).put("status", changed ? "COMMITTED" : "NO_CHANGE");
        snapshot.set("targets", targets == null ? null : targets.deepCopy());
        snapshot.set("originalState", originalState == null ? null : originalState.deepCopy());
        snapshot.set("result", result == null ? null : result.deepCopy());
        putIds(snapshot, "businessAuditIds", businessAuditIds);
        putIds(snapshot, "ruleChangeIds", ruleChangeIds);
        return checked(source, snapshot);
    }

    private static void putIds(ObjectNode snapshot, String field, List<Long> ids) {
        if (ids == null) throw invalid();
        var saved = snapshot.putArray(field);
        for (var id : ids) {
            if (id == null || id <= 0) throw invalid();
            saved.add(id.toString());
        }
    }

    static AuxiliaryRuleOperationReceipt decode(AuxiliaryRuleOperationReceipts.Source source, String snapshot) {
        try {
            var raw = JSON.readTree(snapshot);
            if (!(raw instanceof ObjectNode object)) throw invalid();
            return checked(source, object);
        } catch (JsonProcessingException | IllegalArgumentException corrupt) {
            throw invalid();
        }
    }

    private static AuxiliaryRuleOperationReceipt checked(AuxiliaryRuleOperationReceipts.Source source, ObjectNode node) {
        if (node.size() != FIELDS.size() || !FIELDS.stream().allMatch(node::has)
            || !node.path("formatVersion").isIntegralNumber() || !"1".equals(node.path("formatVersion").asText())
            || !source.action().name().equals(node.path("action").textValue())
            || !source.operationId().equals(node.path("operationId").textValue())
            || !node.path("requestSha256").asText("").matches("[0-9a-f]{64}")
            || !("COMMITTED".equals(node.path("status").textValue()) || "NO_CHANGE".equals(node.path("status").textValue()))
            || !node.path("targets").isArray() || node.path("targets").isEmpty() || !node.path("result").isObject()
            || !validIds(node.path("businessAuditIds")) || !validIds(node.path("ruleChangeIds"))) throw invalid();
        for (var target : node.path("targets")) {
            if (!target.isObject() || !target.path("kind").isTextual() || target.get("kind").textValue().isBlank()
                || !target.path("id").isTextual() || target.get("id").textValue().isBlank()) throw invalid();
        }
        boolean changed = "COMMITTED".equals(node.get("status").textValue());
        if (source.action().isGroup()) {
            if ((!changed && source.action() == AuxiliaryRuleOperationReceipts.Action.GROUP_CREATE)
                || node.get("businessAuditIds").size() != (changed ? 1 : 0) || !node.get("ruleChangeIds").isEmpty()) throw invalid();
        } else if (source.action() == AuxiliaryRuleOperationReceipts.Action.RULE_TEMPLATE_APPLY) {
            var targets = (ArrayNode) node.get("targets");
            if (!changed || !node.get("originalState").isNull() || node.get("businessAuditIds").size() != targets.size()
                || node.get("ruleChangeIds").size() != targets.size()) throw invalid();
            requireTemplateApplyResult(source, targets, node.get("result"));
        } else if (changed && (node.get("businessAuditIds").isEmpty() || node.get("ruleChangeIds").isEmpty())
            || !changed && !node.get("ruleChangeIds").isEmpty()) throw invalid();
        return new AuxiliaryRuleOperationReceipt(node);
    }

    /** 生成与读取收据均按真实提交的整组副本及冻结来源验证，拒绝未知字段和部分结果。 */
    private static void requireTemplateApplyResult(AuxiliaryRuleOperationReceipts.Source source, ArrayNode targets,
        JsonNode result) {
        int count = targets.size();
        var items = result.path("items");
        if (!exactFields(result, TEMPLATE_APPLY_RESULT_FIELDS) || !items.isArray() || items.size() != count
            || !integerEquals(result.path("inputCount"), count) || !integerEquals(result.path("successCount"), count)
            || !integerEquals(result.path("failedCount"), 0) || !integerEquals(result.path("unknownCount"), 0)) throw invalid();

        String userId = Long.toString(source.userId());
        var generatedIds = new HashSet<String>();
        for (int index = 0; index < count; index++) {
            var item = items.get(index);
            var target = targets.get(index);
            String id = item.path("id").textValue();
            String state = item.path("expectedState").textValue();
            if (!exactFields(item, TEMPLATE_APPLY_ITEM_FIELDS) || !integerEquals(item.path("rowNumber"), index + 1)
                || target.size() != 2 || !"RULE".equals(target.path("kind").textValue())
                || !validId(id) || !generatedIds.add(id) || !id.equals(target.path("id").textValue())
                || !item.path("changed").booleanValue() || !"草稿".equals(item.path("status").textValue())
                || state == null || !state.matches("[0-9a-f]{64}")) throw invalid();
            requireFrozenTemplate(item, userId);
        }
    }

    private static void requireFrozenTemplate(JsonNode item, String userId) {
        var frozen = item.path("sourceSnapshot");
        String templateId = item.path("templateId").textValue();
        String code = item.path("templateCode").textValue();
        String version = item.path("version").textValue();
        String revision = item.path("revision").textValue();
        // 已存原结果保留旧快照结构，新采用额外固定实际正版本号。
        boolean versioned = frozen.has("versionNo");
        JsonNode originalFields = versioned ? ((ObjectNode) frozen).deepCopy().remove(java.util.List.of("versionNo")) : frozen;
        if (!exactFields(originalFields, TEMPLATE_SNAPSHOT_FIELDS)
            || versioned && (!validId(frozen.path("versionNo").textValue())
                || !validId(revision) || Long.parseLong(frozen.path("versionNo").textValue()) > Long.parseLong(revision))
            || !validId(templateId) || !templateId.equals(frozen.path("templateId").textValue())
            || !validId(revision) || !revision.equals(frozen.path("revision").textValue())
            || !validTemplateText(code, 256) || code.getBytes(StandardCharsets.UTF_8).length > 256
            || !code.equals(frozen.path("templateCode").textValue())
            || !validTemplateText(version, 64) || !version.equals(frozen.path("version").textValue())
            || !frozen.path("enabled").booleanValue() || !userId.equals(frozen.path("referencedByUserId").textValue())) throw invalid();
        String referencedAt = frozen.path("referencedAt").textValue();
        try {
            if (referencedAt == null || !Instant.parse(referencedAt).toString().equals(referencedAt)) throw invalid();
            var definition = ((ObjectNode) frozen).deepCopy().retain(TEMPLATE_DEFINITION_FIELDS);
            AuxiliaryRuleTemplateService.validateDefinition(definition);
        } catch (DateTimeParseException | BusinessException malformed) {
            throw invalid();
        }
    }

    private static boolean exactFields(JsonNode node, Set<String> fields) {
        return node.isObject() && node.size() == fields.size() && fields.stream().allMatch(node::has);
    }

    private static boolean integerEquals(JsonNode node, int expected) {
        return node.isIntegralNumber() && node.canConvertToInt() && node.intValue() == expected;
    }

    private static boolean validTemplateText(String value, int maxCodePoints) {
        return value != null && !value.isBlank() && value.strip().equals(value)
            && value.codePointCount(0, value.length()) <= maxCodePoints
            && StandardCharsets.UTF_8.newEncoder().canEncode(value) && value.codePoints().noneMatch(Character::isISOControl);
    }

    private static boolean validId(String id) {
        if (id == null || !id.matches("[1-9][0-9]{0,18}")) return false;
        try {
            Long.parseLong(id);
            return true;
        } catch (NumberFormatException malformed) {
            return false;
        }
    }

    private static boolean validIds(JsonNode node) {
        if (!node.isArray()) return false;
        var distinct = new HashSet<String>();
        for (var id : node) {
            if (!validId(id.textValue()) || !distinct.add(id.textValue())) return false;
        }
        return true;
    }

    String afterSnapshot() { return snapshot.toString(); }

    void requireSameRequest(String requestDigest) {
        if (!snapshot.get("requestSha256").textValue().equals(requestDigest)) {
            throw new BusinessException(52033, "原操作标识已用于不同的辅助核算请求", HttpStatus.CONFLICT);
        }
    }

    @FunctionalInterface
    interface Projection {
        /** 按当前资格核全部原目标，再返回原结果中当前可见字段；无权抛原权限异常。 */
        ObjectNode authorizedResult(ArrayNode originalTargets, ObjectNode originalResult);
    }

    Outcome project(Projection projection) {
        ObjectNode visible = projection.authorizedResult(((ArrayNode) snapshot.get("targets")).deepCopy(),
            ((ObjectNode) snapshot.get("result")).deepCopy());
        if (visible == null) throw invalid();
        return new Outcome(snapshot.get("operationId").textValue(), snapshot.get("status").textValue(), visible);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Outcome(String operationId, String status, ObjectNode result) {
        static Outcome unknown(String operationId) { return new Outcome(operationId, "UNKNOWN", null); }
        @Override public String toString() { return "AuxiliaryRuleOperationReceipt.Outcome[" + status + "]"; }
    }

    private static TenantLifecycleFenceException invalid() { return new TenantLifecycleFenceException("辅助规则原操作收据无法核实"); }
}
