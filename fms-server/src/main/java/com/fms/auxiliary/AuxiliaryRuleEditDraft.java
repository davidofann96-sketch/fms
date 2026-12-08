package com.fms.auxiliary;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.List;

record AuxiliaryRuleEditDraft(String operationId, String expectedState, String subjectVersionId, String name,
    AuxiliaryRuleDefinition definition, List<String> businesses, String changeReason, String requestSha256) {

    AuxiliaryRuleEditDraft {
        businesses = List.copyOf(businesses);
    }

    static AuxiliaryRuleEditDraft parse(long ruleId, String rawJson) {
        if (ruleId <= 0) throw new IllegalArgumentException("辅助规则标识无效");
        var request = AuxiliaryRuleCreateDraft.readRequest(rawJson);
        var fields = AuxiliaryRuleCreateDraft.draftFields(request, true);
        String expectedState = request.path("expectedState").textValue();
        if (expectedState == null || !expectedState.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("辅助规则前序无效");
        }

        // 路径身份独立于请求体参与摘要，同一操作键不能移用于另一条规则。
        var digestInput = JsonNodeFactory.instance.objectNode().put("ruleId", Long.toString(ruleId));
        digestInput.set("request", request);
        String digest = AuxiliaryRuleOperationReceipt.requestDigest(AuxiliaryRuleOperationReceipts.Action.RULE_EDIT, digestInput);
        return new AuxiliaryRuleEditDraft(fields.operationId(), expectedState, fields.subjectVersionId(), fields.name(),
            fields.definition(), fields.businesses(), fields.changeReason(), digest);
    }
}
