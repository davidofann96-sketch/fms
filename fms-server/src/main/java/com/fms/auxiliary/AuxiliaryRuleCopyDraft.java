package com.fms.auxiliary;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 辅助规则批量复制请求及原始业务载荷摘要。 */
record AuxiliaryRuleCopyDraft(String operationId, int targetYear, String targetSubjectVersionId,
    List<Item> items, String reason, String requestSha256) {

    private static final Set<String> REQUEST_FIELDS = Set.of("operationId", "targetYear", "targetSubjectVersionId",
        "items", "reason");
    private static final Set<String> ITEM_FIELDS = Set.of("sourceRuleId", "sourceState", "targetName");

    record Item(long sourceRuleId, String sourceState, String targetName) { }

    AuxiliaryRuleCopyDraft {
        items = List.copyOf(items);
    }

    static AuxiliaryRuleCopyDraft parse(String rawJson) {
        var request = AuxiliaryRuleCreateDraft.readRequest(rawJson);
        requireFields(request, REQUEST_FIELDS);
        String operationId = requiredText(request.path("operationId"), "原操作标识");
        String versionId = requiredText(request.path("targetSubjectVersionId"), "目标科目版本标识");
        JsonNode year = request.path("targetYear");
        if (!year.isIntegralNumber() || !year.canConvertToInt() || year.intValue() < 1 || year.intValue() > 9999) {
            throw new IllegalArgumentException("目标年度无效");
        }
        JsonNode reasonNode = request.get("reason");
        String reason = reasonNode == null || reasonNode.isNull() ? null : requireText(reasonNode, "操作原因");

        JsonNode entries = request.path("items");
        if (!entries.isArray() || entries.isEmpty()) throw new IllegalArgumentException("复制规则集合不能为空");
        var items = new ArrayList<Item>();
        var sourceRuleIds = new HashSet<Long>();
        for (JsonNode entry : entries) {
            requireFields(entry, ITEM_FIELDS);
            long id = sourceRuleId(entry.path("sourceRuleId"));
            if (!sourceRuleIds.add(id)) throw new IllegalArgumentException("复制来源规则不能重复");
            String state = requiredText(entry.path("sourceState"), "来源规则前序");
            if (!state.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("来源规则前序无效");
            // 首次写入才核名称容量和 N1，原键重放要保留已提交请求的原文。
            String name = requiredText(entry.path("targetName"), "目标规则名称");
            items.add(new Item(id, state, name));
        }
        String digest = AuxiliaryRuleOperationReceipt.requestDigest(AuxiliaryRuleOperationReceipts.Action.RULE_COPY, request);
        return new AuxiliaryRuleCopyDraft(operationId, year.intValue(), versionId, items, reason, digest);
    }

    private static long sourceRuleId(JsonNode node) {
        if (node.isIntegralNumber() && node.canConvertToLong() && node.longValue() > 0) return node.longValue();
        if (node.isTextual() && node.textValue().matches("[1-9][0-9]{0,18}")) {
            try {
                return Long.parseLong(node.textValue());
            } catch (NumberFormatException outOfRange) {
                throw new IllegalArgumentException("来源规则标识无效");
            }
        }
        throw new IllegalArgumentException("来源规则标识无效");
    }

    private static void requireFields(JsonNode node, Set<String> allowed) {
        if (!node.isObject()) throw new IllegalArgumentException("复制辅助规则字段必须是 JSON 对象");
        var names = node.fieldNames();
        while (names.hasNext()) {
            if (!allowed.contains(names.next())) throw new IllegalArgumentException("复制辅助规则请求包含未知字段");
        }
    }

    private static String requiredText(JsonNode node, String name) {
        String value = requireText(node, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + "不能为空");
        return value;
    }

    private static String requireText(JsonNode node, String name) {
        if (!node.isTextual() || !StandardCharsets.UTF_8.newEncoder().canEncode(node.textValue())) {
            throw new IllegalArgumentException(name + "必须为有效的 Unicode 文本");
        }
        return node.textValue();
    }
}
