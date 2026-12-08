package com.fms.auxiliary;

import com.fasterxml.jackson.databind.JsonNode;
import com.fms.common.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;

record AuxiliaryRuleTemplateApplication(Mode mode, String tenantCode, int year, String versionCode,
    String operationId, List<Item> items, String requestSha256) {
    private static final Set<String> FIELDS = Set.of("mode", "tenantCode", "year", "versionCode", "operationId", "items");
    private static final Set<String> ITEM_FIELDS = Set.of("templateId", "version", "versionNo", "expectedRevision", "selected", "targetName");

    enum Mode { PREVIEW, APPLY }
    record Item(int rowNumber, long templateId, String version, Long versionNo, long expectedRevision, boolean selected,
                String targetName) {}

    static AuxiliaryRuleTemplateApplication parse(String body) {
        var request = AuxiliaryRuleCreateDraft.readRequest(body);
        checkFields(request, FIELDS);
        Mode mode = switch (request.path("mode").asText("")) {
            case "PREVIEW" -> Mode.PREVIEW;
            case "APPLY" -> Mode.APPLY;
            default -> throw invalid();
        };
        var year = request.path("year");
        if (!year.isIntegralNumber() || !year.canConvertToInt() || year.intValue() < 1 || year.intValue() > 9999) throw invalid();
        String tenantCode = request.has("tenantCode") ? text(request.path("tenantCode")) : null;
        String versionCode = text(request.path("versionCode"));
        String operationId = request.has("operationId") ? text(request.path("operationId")) : null;
        if (mode == Mode.APPLY && operationId == null) throw invalid();

        var entries = request.path("items");
        if (!entries.isArray() || entries.isEmpty()) throw invalid();
        var items = new ArrayList<Item>();
        var ids = new HashSet<Long>();
        for (JsonNode entry : entries) {
            checkFields(entry, ITEM_FIELDS);
            long templateId = decimal(entry.path("templateId"));
            var selected = entry.path("selected");
            if (!ids.add(templateId) || !selected.isBoolean()) throw invalid();
            String targetName = entry.has("targetName") ? text(entry.path("targetName")) : null;
            Long versionNo = entry.has("versionNo") ? decimal(entry.path("versionNo")) : null;
            items.add(new Item(items.size() + 1, templateId, text(entry.path("version")), versionNo,
                decimal(entry.path("expectedRevision")), selected.booleanValue(), targetName));
        }
        if (mode == Mode.APPLY && items.stream().noneMatch(Item::selected)) throw invalid();
        String digest = mode == Mode.APPLY
            ? AuxiliaryRuleOperationReceipt.requestDigest(AuxiliaryRuleOperationReceipts.Action.RULE_TEMPLATE_APPLY, request) : null;
        return new AuxiliaryRuleTemplateApplication(mode, tenantCode, year.intValue(), versionCode, operationId,
            List.copyOf(items), digest);
    }

    private static void checkFields(JsonNode node, Set<String> allowed) {
        if (!node.isObject()) throw invalid();
        var names = node.fieldNames();
        while (names.hasNext()) if (!allowed.contains(names.next())) throw invalid();
    }

    private static long decimal(JsonNode value) {
        if (!value.isTextual() || !value.textValue().matches("[1-9][0-9]{0,18}")) throw invalid();
        try {
            return Long.parseLong(value.textValue());
        } catch (NumberFormatException tooLarge) {
            throw invalid();
        }
    }

    private static String text(JsonNode value) {
        if (!value.isTextual() || value.textValue().isBlank()
            || !StandardCharsets.UTF_8.newEncoder().canEncode(value.textValue())) throw invalid();
        return value.textValue();
    }

    private static BusinessException invalid() {
        return new BusinessException(4002, "辅助规则模板应用请求字段无效", HttpStatus.BAD_REQUEST);
    }
}
