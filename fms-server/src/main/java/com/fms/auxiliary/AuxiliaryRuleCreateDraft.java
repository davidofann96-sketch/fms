package com.fms.auxiliary;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.subject.AuxiliaryRuleSubjectScope;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 完整规则新增请求及绑定原始业务 JSON 的操作摘要。 */
record AuxiliaryRuleCreateDraft(String operationId, String subjectVersionId, String name,
    AuxiliaryRuleDefinition definition, List<String> businesses, String changeReason, String requestSha256) {

    private static final ObjectMapper JSON = new ObjectMapper().enable(
        DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Set<String> REQUEST_FIELDS = Set.of("operationId", "expectedState", "reason", "subjectVersionId",
        "name", "scopeKind", "scopeRefs", "dimensions", "businesses", "changeReason");
    private static final Set<String> DIMENSION_FIELDS = Set.of("dimTypeId", "required", "multiValue");
    private static final Set<String> BUSINESSES = Set.of("期初", "凭证");

    AuxiliaryRuleCreateDraft {
        businesses = List.copyOf(businesses);
    }

    static AuxiliaryRuleCreateDraft parse(String rawJson) {
        return parse(readRequest(rawJson));
    }

    static ObjectNode readRequest(String rawJson) {
        if (rawJson == null) throw invalid("辅助规则请求不能为空");
        try {
            JsonNode root = JSON.readTree(rawJson);
            if (!(root instanceof ObjectNode request)) throw invalid("辅助规则请求必须是 JSON 对象");
            return request;
        } catch (JsonProcessingException malformed) {
            throw invalid("辅助规则请求不是有效的 JSON 对象");
        }
    }

    /** 仅供已严格拒绝重复 JSON 字段、保留原数组及缺省区别的请求入口调用。 */
    static AuxiliaryRuleCreateDraft parse(ObjectNode request) {
        var fields = draftFields(request, false);
        String digest = AuxiliaryRuleOperationReceipt.requestDigest(AuxiliaryRuleOperationReceipts.Action.RULE_CREATE, request);
        return new AuxiliaryRuleCreateDraft(fields.operationId(), fields.subjectVersionId(), fields.name(), fields.definition(),
            fields.businesses(), fields.changeReason(), digest);
    }

    static Fields draftFields(ObjectNode request, boolean editing) {
        requireFields(request, REQUEST_FIELDS);
        if (!editing && request.hasNonNull("expectedState")) throw invalid("新增辅助规则不能指定已有规则前序");
        String operationId = text(request.get("operationId"), "原操作标识");
        String versionId = text(request.get("subjectVersionId"), "科目版本标识");
        String name = text(request.get("name"), "辅助规则名称");
        AuxiliaryRuleDefinition.ScopeKind kind = scopeKind(request.get("scopeKind"));
        List<String> references = textArray(request.get("scopeRefs"), "科目范围引用");
        if (kind == AuxiliaryRuleDefinition.ScopeKind.GROUP
            && (references.size() < 2 || !references.stream().allMatch(AuxiliaryRuleSubjectScope::isStableSubjectId))) {
            throw invalid("科目组须选择至少两个不同的稳定科目标识");
        }
        List<String> businesses = textArray(request.get("businesses"), "适用业务");
        if (!BUSINESSES.containsAll(businesses)) throw invalid("辅助规则适用业务无效");
        String reason = optionalText(request.get("reason"), "操作原因");
        String changeReason = optionalText(request.get("changeReason"), "规则变更原因");
        if (editing && (changeReason == null || changeReason.isBlank())) throw invalid("规则变更原因不能为空");
        var definition = new AuxiliaryRuleDefinition(1, kind, references, dimensions(request.get("dimensions")), null);
        return new Fields(operationId, versionId, name, definition, businesses, changeReason != null ? changeReason : reason);
    }

    record Fields(String operationId, String subjectVersionId, String name, AuxiliaryRuleDefinition definition,
        List<String> businesses, String changeReason) { }

    /** 同键已经提交时先回读原结果，只有首次取得名称时应用当前命名容量。 */
    String nameKey() { return AuxiliaryNameKey.forNewRuleName(name); }

    private static AuxiliaryRuleDefinition.ScopeKind scopeKind(JsonNode value) {
        String name = text(value, "科目范围类型");
        try {
            return AuxiliaryRuleDefinition.ScopeKind.valueOf(name);
        } catch (IllegalArgumentException malformed) {
            throw invalid("辅助规则科目范围类型无效");
        }
    }

    private static List<AuxiliaryRuleDefinition.Dimension> dimensions(JsonNode values) {
        if (values == null || !values.isArray() || values.isEmpty()) throw invalid("辅助规则维度不能为空");
        var result = new ArrayList<AuxiliaryRuleDefinition.Dimension>();
        var ids = new HashSet<String>();
        for (JsonNode value : values) {
            requireFields(value, DIMENSION_FIELDS);
            String id = text(value.get("dimTypeId"), "维度标识");
            if (!ids.add(id)) throw invalid("辅助规则维度标识不能重复");
            JsonNode required = value.path("required");
            JsonNode multiValue = value.path("multiValue");
            if (!required.isBoolean() || !multiValue.isBoolean()) {
                throw invalid("各辅助维度必须明确标注是否必填和是否允许多值");
            }
            result.add(new AuxiliaryRuleDefinition.Dimension(id, required.booleanValue(), multiValue.booleanValue()));
        }
        return result;
    }

    private static List<String> textArray(JsonNode values, String field) {
        if (values == null || !values.isArray() || values.isEmpty()) throw invalid(field + "不能为空");
        var result = new ArrayList<String>();
        var unique = new HashSet<String>();
        for (JsonNode value : values) {
            String input = text(value, field);
            if (!unique.add(input)) throw invalid(field + "不能重复");
            result.add(input);
        }
        return result;
    }

    private static void requireFields(JsonNode value, Set<String> allowed) {
        if (value == null || !value.isObject()) throw invalid("辅助规则字段必须是 JSON 对象");
        var names = value.fieldNames();
        while (names.hasNext()) {
            if (!allowed.contains(names.next())) throw invalid("辅助规则请求包含未知字段");
        }
    }

    private static String text(JsonNode value, String field) {
        String input = optionalText(value, field);
        if (input == null || input.isBlank()) throw invalid(field + "不能为空");
        return input;
    }

    private static String optionalText(JsonNode value, String field) {
        if (value == null || value.isNull()) return null;
        if (!value.isTextual() || !StandardCharsets.UTF_8.newEncoder().canEncode(value.textValue())) {
            throw invalid(field + "必须为有效的 Unicode 文本");
        }
        return value.textValue();
    }

    private static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }
}
