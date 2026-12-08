package com.fms.report;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;

/** 原映射仍按数组存储。固定定义使用带版本行定义的对象，无损经过原行映射列。 */
record ReportTemplateLineSources(List<ReportTemplateSubjectMappingResponse> mappings,
    ReportTemplateLineDefinition definition) {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<List<ReportTemplateSubjectMappingResponse>> MAPPINGS = new TypeReference<>() {};

    static String encode(ReportTemplateLineResponse line) {
        Object value = line.definition() == null ? line.sourceSubjectMappings()
            : new ReportTemplateLineSources(line.sourceSubjectMappings(), line.definition());
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("报表模板行映射无法编码", failure);
        }
    }

    static ReportTemplateLineSources decode(String encoded) {
        if (encoded == null) return new ReportTemplateLineSources(null, null);
        try {
            var node = JSON.readTree(encoded);
            if (node == null) throw new IllegalArgumentException("报表模板行映射不可核实");
            if (node.isNull()) return new ReportTemplateLineSources(null, null);
            if (node.isArray()) return new ReportTemplateLineSources(JSON.convertValue(node, MAPPINGS), null);
            var stored = JSON.treeToValue(node, ReportTemplateLineSources.class);
            if (stored.mappings() == null || stored.definition() == null || stored.definition().version() != 1) {
                throw new IllegalArgumentException("报表模板行映射定义不完整");
            }
            return stored;
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("报表模板行映射不可核实", failure);
        }
    }
}
