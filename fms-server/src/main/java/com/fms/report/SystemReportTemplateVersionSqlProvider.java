package com.fms.report;

import java.util.Map;

/** 公共版本 SQL；只接受行数据，调用方不能提供物理表或 SQL 片段。 */
public final class SystemReportTemplateVersionSqlProvider {
    static final String COLUMNS = """
        template_code, version_code, configuration_state, version_origin, missing_fields_json,
        original_payload_json, original_payload_sha256, template_metadata_json, lines_json,
        visible_columns_json, subject_version_code, original_published_at_iso,
        reason, operator_name, change_summary, content_sha256
        """;

    private SystemReportTemplateVersionSqlProvider() {
    }

    public static String insert(Map<String, Object> parameters) {
        if (parameters == null || !(parameters.get("row") instanceof ReportTemplateVersionRow row)) {
            throw new IllegalArgumentException("公共报表版本行不能为空");
        }
        ReportTemplateVersionIntegrity.validate(ReportTemplateVersionIntegrity.Scope.SYSTEM, row);
        return "INSERT INTO `platform_system_report_template_version` (" + COLUMNS + ") " + """
            VALUES (#{row.templateCode,jdbcType=VARCHAR}, #{row.versionCode,jdbcType=VARCHAR},
                    #{row.configurationState,jdbcType=VARCHAR}, #{row.versionOrigin,jdbcType=VARCHAR},
                    #{row.missingFieldsJson,jdbcType=LONGVARCHAR}, #{row.originalPayloadJson,jdbcType=LONGVARCHAR},
                    #{row.originalPayloadSha256,jdbcType=VARCHAR}, #{row.templateMetadataJson,jdbcType=LONGVARCHAR},
                    #{row.linesJson,jdbcType=LONGVARCHAR}, #{row.visibleColumnsJson,jdbcType=LONGVARCHAR},
                    #{row.subjectVersionCode,jdbcType=VARCHAR}, #{row.originalPublishedAtIso,jdbcType=VARCHAR},
                    #{row.reason,jdbcType=LONGVARCHAR}, #{row.operatorName,jdbcType=VARCHAR},
                    #{row.changeSummary,jdbcType=LONGVARCHAR}, #{row.contentSha256,jdbcType=VARCHAR})
            """;
    }
}
