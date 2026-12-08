package com.fms.auxiliary;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public record AuxiliaryValueExportRequest(String tenantCode, String dimCode, String format, List<String> selectedIds,
    String nameKeyword, String codeKeyword, String status, String parentGroupId) {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Set<String> FIELDS = Set.of("tenantCode", "dimCode", "format", "selectedIds", "nameKeyword",
        "codeKeyword", "status", "parentGroupId");

    static AuxiliaryValueExportRequest parse(String body) {
        try {
            var root = JSON.readTree(body);
            if (root == null || !root.isObject()) throw invalid();
            var names = root.fieldNames();
            while (names.hasNext()) if (!FIELDS.contains(names.next())) throw invalid();
            var ids = root.get("selectedIds");
            List<String> selected = null;
            if (ids != null) {
                if (!ids.isArray() || ids.isEmpty()) throw invalid();
                var values = new ArrayList<String>();
                for (var id : ids) {
                    if (!id.isTextual()) throw invalid();
                    values.add(id.textValue());
                }
                selected = List.copyOf(values);
            }
            return new AuxiliaryValueExportRequest(text(root, "tenantCode"), text(root, "dimCode"), text(root, "format"), selected,
                text(root, "nameKeyword"), text(root, "codeKeyword"), text(root, "status"), text(root, "parentGroupId"));
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw invalid();
        }
    }

    private static String text(JsonNode root, String name) {
        var value = root.get(name);
        if (value == null) return null;
        if (!value.isTextual()) throw invalid();
        return value.textValue();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("辅助值导出参数无效");
    }
}
