package com.fms.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 固定公共表写入；快照先强校验，SQL 只绑定解析后的值，不接收独立当前配置。 */
public final class SystemReportTemplateConfigurationSqlProvider {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(DeserializationFeature.USE_BIG_INTEGER_FOR_INTS);

    private SystemReportTemplateConfigurationSqlProvider() { }

    public static String insertCurrent(Map<String, Object> parameters) {
        ReportTemplateVersionRow row = validated(parameters);
        parameters.put("current", scalars(parse(row.templateMetadataJson()), List.of(
            "templateName", "accountingStandard", "reportType", "source", "sourceTemplateCode", "enabled", "lineCount", "publishStatus")));
        return """
            INSERT INTO `platform_system_report_template`
              (template_code,template_name,accounting_standard,report_type,source,source_template_code,
               enabled,line_count,publish_status,subject_version_code,current_version,visible_columns_json,original_updated_at_iso)
            VALUES (#{row.templateCode,jdbcType=VARCHAR},#{current.templateName,jdbcType=VARCHAR},
              #{current.accountingStandard,jdbcType=VARCHAR},#{current.reportType,jdbcType=VARCHAR},
              #{current.source,jdbcType=VARCHAR},#{current.sourceTemplateCode,jdbcType=VARCHAR},
              #{current.enabled,jdbcType=BOOLEAN},#{current.lineCount,jdbcType=INTEGER},#{current.publishStatus,jdbcType=VARCHAR},
              #{row.subjectVersionCode,jdbcType=VARCHAR},#{row.versionCode,jdbcType=VARCHAR},
              #{row.visibleColumnsJson,jdbcType=LONGVARCHAR},#{row.originalPublishedAtIso,jdbcType=VARCHAR})
            """;
    }

    public static String updateCurrent(Map<String, Object> parameters) {
        ReportTemplateVersionRow row = validated(parameters);
        parameters.put("current", scalars(parse(row.templateMetadataJson()), List.of(
            "templateName", "accountingStandard", "reportType", "source", "sourceTemplateCode", "enabled", "lineCount", "publishStatus")));
        return """
            UPDATE `platform_system_report_template` SET
              template_name=#{current.templateName,jdbcType=VARCHAR},
              accounting_standard=#{current.accountingStandard,jdbcType=VARCHAR},
              report_type=#{current.reportType,jdbcType=VARCHAR}, source=#{current.source,jdbcType=VARCHAR},
              source_template_code=#{current.sourceTemplateCode,jdbcType=VARCHAR},
              enabled=#{current.enabled,jdbcType=BOOLEAN}, line_count=#{current.lineCount,jdbcType=INTEGER},
              publish_status=#{current.publishStatus,jdbcType=VARCHAR},
              subject_version_code=#{row.subjectVersionCode,jdbcType=VARCHAR},
              current_version=#{row.versionCode,jdbcType=VARCHAR},
              visible_columns_json=#{row.visibleColumnsJson,jdbcType=LONGVARCHAR},
              original_updated_at_iso=#{row.originalPublishedAtIso,jdbcType=VARCHAR}
            WHERE template_code=#{row.templateCode} AND BINARY template_code=BINARY #{row.templateCode}
            """;
    }

    public static String deleteLines(Map<String, Object> parameters) {
        validated(parameters);
        return "DELETE FROM `platform_system_report_template_line` WHERE template_code=#{row.templateCode} AND BINARY template_code=BINARY #{row.templateCode}";
    }

    public static String insertLine(Map<String, Object> parameters) {
        ReportTemplateVersionRow row = validated(parameters);
        JsonNode lines = parse(row.linesJson());
        if (!(parameters.get("lineIndex") instanceof Integer index) || index < 0 || index >= lines.size()) throw invalid();
        parameters.put("line", scalars(lines.get(index), List.of("itemKey", "lineNo", "itemCode", "itemName", "itemType",
            "displayType", "displayFormat", "indentLevel", "bold", "visible", "remark", "sourceSubjects", "sourceSubjectMappings", "formula")));
        return """
            INSERT INTO `platform_system_report_template_line`
              (template_code,item_key,line_no,item_code,item_name,item_type,display_type,display_format,
               indent_level,bold,visible,remark,source_subjects_json,source_subject_mappings_json,formula)
            VALUES (#{row.templateCode,jdbcType=VARCHAR},#{line.itemKey,jdbcType=VARCHAR},#{line.lineNo,jdbcType=INTEGER},
              #{line.itemCode,jdbcType=VARCHAR},#{line.itemName,jdbcType=VARCHAR},#{line.itemType,jdbcType=VARCHAR},
              #{line.displayType,jdbcType=VARCHAR},#{line.displayFormat,jdbcType=VARCHAR},#{line.indentLevel,jdbcType=INTEGER},
              #{line.bold,jdbcType=BOOLEAN},#{line.visible,jdbcType=BOOLEAN},#{line.remark,jdbcType=LONGVARCHAR},
              #{line.sourceSubjects,jdbcType=LONGVARCHAR},#{line.sourceSubjectMappings,jdbcType=LONGVARCHAR},#{line.formula,jdbcType=LONGVARCHAR})
            """;
    }

    static int publicationLineCount(ReportTemplateVersionRow row) {
        ReportTemplateVersionIntegrity.requireComplete(ReportTemplateVersionIntegrity.Scope.SYSTEM, row);
        if (!"已发布".equals(parse(row.templateMetadataJson()).get("publishStatus").textValue())) throw invalid();
        return parse(row.linesJson()).size();
    }

    private static ReportTemplateVersionRow validated(Map<String, Object> parameters) {
        if (parameters == null || !(parameters.get("row") instanceof ReportTemplateVersionRow row)) throw invalid();
        return ReportTemplateVersionIntegrity.requireComplete(ReportTemplateVersionIntegrity.Scope.SYSTEM, row);
    }

    private static Map<String, Object> scalars(JsonNode node, List<String> names) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (String name : names) {
            JsonNode value = node.get(name);
            values.put(name, value.isNull() ? null : value.isTextual() ? value.textValue()
                : value.isBoolean() ? value.booleanValue() : value.isIntegralNumber() ? value.intValue() : value.toString());
        }
        return values;
    }

    private static JsonNode parse(String value) {
        try { return JSON.readTree(value); }
        catch (IOException failure) { throw invalid(); }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("公共报表完整配置写入参数不符合约束");
    }
}
