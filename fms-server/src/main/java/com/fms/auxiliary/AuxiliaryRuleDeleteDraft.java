package com.fms.auxiliary;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.nio.charset.StandardCharsets;
import java.util.Set;

record AuxiliaryRuleDeleteDraft(String operationId, String expectedState, String reason, String requestSha256) {
    private static final Set<String> FIELDS = Set.of("operationId", "expectedState", "reason");

    static AuxiliaryRuleDeleteDraft parse(long ruleId, String rawJson) {
        if (ruleId <= 0) throw new IllegalArgumentException("辅助规则标识无效");
        var request = AuxiliaryRuleCreateDraft.readRequest(rawJson);
        var names = request.fieldNames();
        while (names.hasNext()) {
            if (!FIELDS.contains(names.next())) throw new IllegalArgumentException("删除辅助规则请求包含未知字段");
        }
        String operationId = requireText(request.get("operationId"), "原操作标识");
        String expectedState = requireText(request.get("expectedState"), "辅助规则前序");
        if (!expectedState.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("辅助规则前序无效");
        var reason = request.get("reason");
        String originalReason = reason == null || reason.isNull() ? null : requireText(reason, "删除原因");
        var digestInput = JsonNodeFactory.instance.objectNode().put("ruleId", Long.toString(ruleId));
        digestInput.set("request", request);
        var digest = AuxiliaryRuleOperationReceipt.requestDigest(AuxiliaryRuleOperationReceipts.Action.RULE_DELETE, digestInput);
        return new AuxiliaryRuleDeleteDraft(operationId, expectedState, originalReason, digest);
    }

    private static String requireText(JsonNode node, String field) {
        if (node == null || !node.isTextual() || node.textValue().isBlank()
            || !StandardCharsets.UTF_8.newEncoder().canEncode(node.textValue())) {
            throw new IllegalArgumentException(field + "无效");
        }
        return node.textValue();
    }
}
