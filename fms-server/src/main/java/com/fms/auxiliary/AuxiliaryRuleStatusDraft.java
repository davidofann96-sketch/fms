package com.fms.auxiliary;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 单项及批量辅助规则启停请求，保留原载荷供操作摘要使用。 */
record AuxiliaryRuleStatusDraft(String operationId, List<Target> targets, boolean enabled, boolean confirmedImpact,
    String reason, ObjectNode digestInput) {

    private static final Set<String> SINGLE_FIELDS = Set.of("operationId", "expectedState", "enabled",
        "confirmedImpact", "reason");
    private static final Set<String> BATCH_FIELDS = Set.of("operationId", "items", "enabled", "confirmedImpact", "reason");
    private static final Set<String> TARGET_FIELDS = Set.of("ruleId", "expectedState");

    record Target(long ruleId, String expectedState) { }

    AuxiliaryRuleStatusDraft {
        targets = List.copyOf(targets);
        digestInput = digestInput.deepCopy();
    }

    @Override
    public ObjectNode digestInput() { return digestInput.deepCopy(); }

    static AuxiliaryRuleStatusDraft parseSingle(long ruleId, String rawJson) {
        if (ruleId <= 0) throw new IllegalArgumentException("辅助规则标识无效");
        var request = AuxiliaryRuleCreateDraft.readRequest(rawJson);
        requireFields(request, SINGLE_FIELDS);
        var target = new Target(ruleId, expectedState(request.path("expectedState")));

        var digestInput = JsonNodeFactory.instance.objectNode().put("ruleId", Long.toString(ruleId));
        digestInput.set("request", request);
        return statusDraft(request, List.of(target), digestInput);
    }

    static AuxiliaryRuleStatusDraft parseBatch(String rawJson) {
        var request = AuxiliaryRuleCreateDraft.readRequest(rawJson);
        requireFields(request, BATCH_FIELDS);
        var items = request.path("items");
        if (!items.isArray() || items.isEmpty()) throw new IllegalArgumentException("启停规则集合不能为空");

        var targets = new ArrayList<Target>();
        var ids = new HashSet<Long>();
        for (var item : items) {
            requireFields(item, TARGET_FIELDS);
            long ruleId = ruleId(item.path("ruleId"));
            if (!ids.add(ruleId)) throw new IllegalArgumentException("启停规则标识不能重复");
            targets.add(new Target(ruleId, expectedState(item.path("expectedState"))));
        }
        return statusDraft(request, targets, request);
    }

    private static AuxiliaryRuleStatusDraft statusDraft(ObjectNode request, List<Target> targets, ObjectNode digestInput) {
        String operationId = requiredText(request.path("operationId"), "原操作标识");
        boolean enabled = booleanField(request.path("enabled"), "规则目标状态");
        var confirmation = request.get("confirmedImpact");
        boolean confirmedImpact = confirmation != null && booleanField(confirmation, "规则影响确认");
        var reasonNode = request.get("reason");
        String reason = reasonNode == null || reasonNode.isNull() ? null : requiredText(reasonNode, "操作原因");
        return new AuxiliaryRuleStatusDraft(operationId, targets, enabled, confirmedImpact, reason, digestInput);
    }

    private static boolean booleanField(JsonNode value, String field) {
        if (!value.isBoolean()) throw new IllegalArgumentException(field + "必须为布尔值");
        return value.booleanValue();
    }

    private static long ruleId(JsonNode value) {
        if (value.isIntegralNumber() && value.canConvertToLong() && value.longValue() > 0) return value.longValue();
        if (value.isTextual() && value.textValue().matches("[1-9][0-9]{0,18}")) {
            try {
                return Long.parseLong(value.textValue());
            } catch (NumberFormatException outOfRange) {
                throw new IllegalArgumentException("辅助规则标识无效");
            }
        }
        throw new IllegalArgumentException("辅助规则标识无效");
    }

    private static String expectedState(JsonNode value) {
        if (!value.isTextual() || !value.textValue().matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("辅助规则前序无效");
        }
        return value.textValue();
    }

    private static void requireFields(JsonNode value, Set<String> allowed) {
        if (!value.isObject()) throw new IllegalArgumentException("启停辅助规则字段必须是 JSON 对象");
        var names = value.fieldNames();
        while (names.hasNext()) {
            if (!allowed.contains(names.next())) throw new IllegalArgumentException("启停辅助规则请求包含未知字段");
        }
    }

    private static String requiredText(JsonNode value, String field) {
        if (!value.isTextual() || value.textValue().isBlank()
            || !StandardCharsets.UTF_8.newEncoder().canEncode(value.textValue())) {
            throw new IllegalArgumentException(field + "必须为非空的有效 Unicode 文本");
        }
        return value.textValue();
    }
}
