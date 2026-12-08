package com.fms.report;

import com.fms.tenant.TenantTableRouteService;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 公共配置固定查询入口。 */
@Mapper
interface SystemReportTemplateCurrentMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT template_code AS templateCode, template_name AS templateName,
          accounting_standard AS accountingStandard, report_type AS reportType,
          source, source_template_code AS sourceTemplateCode, enabled,
          line_count AS lineCount, publish_status AS publishStatus,
          subject_version_code AS subjectVersionCode, current_version AS currentVersion,
          visible_columns_json AS visibleColumnsJson, original_updated_at_iso AS originalUpdatedAtIso
        FROM `${scope.platformSystemReportTemplateTable}`
        ORDER BY BINARY template_code
        """)
    List<SystemReportTemplateCurrentRow> selectRawCurrentTemplatesForRead(
        @Param("scope") TenantTableRouteService.ReportReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template'))"/>
        SELECT template_code AS templateCode, template_name AS templateName,
          accounting_standard AS accountingStandard, report_type AS reportType,
          source, source_template_code AS sourceTemplateCode, enabled,
          line_count AS lineCount, publish_status AS publishStatus,
          subject_version_code AS subjectVersionCode, current_version AS currentVersion,
          visible_columns_json AS visibleColumnsJson, original_updated_at_iso AS originalUpdatedAtIso
        FROM `${table}`
        WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        <if test="lockPublication">FOR SHARE</if>
        </script>
        """)
    SystemReportTemplateCurrentRow selectRawCurrentForWrite(
        @Param("scope") TenantTableRouteService.ReportWriteScope scope,
        @Param("templateCode") String templateCode, @Param("lockPublication") boolean lockPublication);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$SystemReportTemplateWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template'))"/>
        SELECT template_code AS templateCode, template_name AS templateName,
          accounting_standard AS accountingStandard, report_type AS reportType,
          source, source_template_code AS sourceTemplateCode, enabled,
          line_count AS lineCount, publish_status AS publishStatus,
          subject_version_code AS subjectVersionCode, current_version AS currentVersion,
          visible_columns_json AS visibleColumnsJson, original_updated_at_iso AS originalUpdatedAtIso
        FROM `${table}` WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        </script>
        """)
    SystemReportTemplateCurrentRow selectRawCurrentForSystemWrite(
        @Param("scope") TenantTableRouteService.SystemReportTemplateWriteScope scope,
        @Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportInitializationScope@requireForSourceSql(scope, sourceTemplateCode, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template'))"/>
        SELECT template_code AS templateCode, template_name AS templateName,
          accounting_standard AS accountingStandard, report_type AS reportType,
          source, source_template_code AS sourceTemplateCode, enabled,
          line_count AS lineCount, publish_status AS publishStatus,
          subject_version_code AS subjectVersionCode, current_version AS currentVersion,
          visible_columns_json AS visibleColumnsJson, original_updated_at_iso AS originalUpdatedAtIso
        FROM `${table}` WHERE template_code=#{sourceTemplateCode} AND BINARY template_code=BINARY #{sourceTemplateCode}
        FOR SHARE
        </script>
        """)
    SystemReportTemplateCurrentRow selectRawCurrentForInitialization(
        @Param("scope") TenantTableRouteService.ReportInitializationScope scope,
        @Param("sourceTemplateCode") String sourceTemplateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT template_code AS templateCode, template_name AS templateName,
          accounting_standard AS accountingStandard, report_type AS reportType,
          source, source_template_code AS sourceTemplateCode, enabled,
          line_count AS lineCount, publish_status AS publishStatus,
          subject_version_code AS subjectVersionCode, current_version AS currentVersion,
          visible_columns_json AS visibleColumnsJson, original_updated_at_iso AS originalUpdatedAtIso
        FROM `platform_system_report_template`
        ORDER BY BINARY template_code
        """)
    List<SystemReportTemplateCurrentRow> selectRawCurrentTemplates();

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT template_code AS templateCode, template_name AS templateName,
          accounting_standard AS accountingStandard, report_type AS reportType,
          source, source_template_code AS sourceTemplateCode, enabled,
          line_count AS lineCount, publish_status AS publishStatus,
          subject_version_code AS subjectVersionCode, current_version AS currentVersion,
          visible_columns_json AS visibleColumnsJson, original_updated_at_iso AS originalUpdatedAtIso
        FROM `platform_system_report_template`
        WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        """)
    SystemReportTemplateCurrentRow selectRawCurrent(@Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT template_code FROM platform_system_report_template
        WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode} FOR SHARE
        """)
    String lockCreationPublication(@Param("templateCode") String templateCode);

    default List<SystemReportTemplateCurrentRow> findCurrentTemplatesForRead(
        TenantTableRouteService.ReportReadScope scope) {
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        TenantTableRouteService.ReportReadScope.requireForSql(scope);
        List<SystemReportTemplateCurrentRow> rows = selectRawCurrentTemplatesForRead(scope);
        scope.afterSql();
        return checkedCurrentTemplates(rows);
    }

    default List<SystemReportTemplateCurrentRow> findCurrentTemplates() {
        return checkedCurrentTemplates(selectRawCurrentTemplates());
    }

    private static List<SystemReportTemplateCurrentRow> checkedCurrentTemplates(List<SystemReportTemplateCurrentRow> rows) {
        if (rows == null) throw invalidIdentity();
        Set<String> codes = new HashSet<>();
        return rows.stream().map(row -> {
            if (row == null || row.templateCode() == null || row.templateCode().isBlank()
                || row.templateCode().codePointCount(0, row.templateCode().length()) > 128
                || !codes.add(row.templateCode())) throw invalidIdentity();
            return row;
        }).toList();
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT template_code AS templateCode, item_key AS itemKey, line_no AS lineNo,
          item_code AS itemCode, item_name AS itemName, item_type AS itemType,
          display_type AS displayType, display_format AS displayFormat, indent_level AS indentLevel,
          bold, visible, remark, source_subjects_json AS sourceSubjectsJson,
          source_subject_mappings_json AS sourceSubjectMappingsJson, formula
        FROM `platform_system_report_template_line`
        WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        ORDER BY line_no, item_key
        """)
    List<SystemReportTemplateLineRow> selectRawLines(@Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT template_code AS templateCode, item_key AS itemKey, line_no AS lineNo,
          item_code AS itemCode, item_name AS itemName, item_type AS itemType,
          display_type AS displayType, display_format AS displayFormat, indent_level AS indentLevel,
          bold, visible, remark, source_subjects_json AS sourceSubjectsJson,
          source_subject_mappings_json AS sourceSubjectMappingsJson, formula
        FROM `${scope.platformSystemReportTemplateLineTable}`
        WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        ORDER BY line_no, item_key
        """)
    List<SystemReportTemplateLineRow> selectRawLinesForRead(
        @Param("scope") TenantTableRouteService.ReportReadScope scope,
        @Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template_line'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template_line'))"/>
        SELECT template_code AS templateCode, item_key AS itemKey, line_no AS lineNo,
          item_code AS itemCode, item_name AS itemName, item_type AS itemType,
          display_type AS displayType, display_format AS displayFormat, indent_level AS indentLevel,
          bold, visible, remark, source_subjects_json AS sourceSubjectsJson,
          source_subject_mappings_json AS sourceSubjectMappingsJson, formula
        FROM `${table}`
        WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        ORDER BY line_no, item_key
        </script>
        """)
    List<SystemReportTemplateLineRow> selectRawLinesForWrite(
        @Param("scope") TenantTableRouteService.ReportWriteScope scope,
        @Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$SystemReportTemplateWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template_line'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template_line'))"/>
        SELECT template_code AS templateCode, item_key AS itemKey, line_no AS lineNo,
          item_code AS itemCode, item_name AS itemName, item_type AS itemType,
          display_type AS displayType, display_format AS displayFormat, indent_level AS indentLevel,
          bold, visible, remark, source_subjects_json AS sourceSubjectsJson,
          source_subject_mappings_json AS sourceSubjectMappingsJson, formula
        FROM `${table}` WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        ORDER BY line_no, item_key
        </script>
        """)
    List<SystemReportTemplateLineRow> selectRawLinesForSystemWrite(
        @Param("scope") TenantTableRouteService.SystemReportTemplateWriteScope scope,
        @Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportInitializationScope@requireForSourceSql(scope, sourceTemplateCode, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template_line'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template_line'))"/>
        SELECT template_code AS templateCode, item_key AS itemKey, line_no AS lineNo,
          item_code AS itemCode, item_name AS itemName, item_type AS itemType,
          display_type AS displayType, display_format AS displayFormat, indent_level AS indentLevel,
          bold, visible, remark, source_subjects_json AS sourceSubjectsJson,
          source_subject_mappings_json AS sourceSubjectMappingsJson, formula
        FROM `${table}` WHERE template_code=#{sourceTemplateCode} AND BINARY template_code=BINARY #{sourceTemplateCode}
        ORDER BY line_no, item_key
        </script>
        """)
    List<SystemReportTemplateLineRow> selectRawLinesForInitialization(
        @Param("scope") TenantTableRouteService.ReportInitializationScope scope,
        @Param("sourceTemplateCode") String sourceTemplateCode);

    default Optional<SystemReportTemplateCurrentRow> findCurrent(String templateCode) {
        requireTemplateCode(templateCode);
        SystemReportTemplateCurrentRow row = selectRawCurrent(templateCode);
        if (row == null) return Optional.empty();
        if (!templateCode.equals(row.templateCode())) throw invalidIdentity();
        return Optional.of(row);
    }

    default Optional<SystemReportTemplateCurrentRow> findCurrentForWrite(
        TenantTableRouteService.ReportWriteScope scope, String templateCode) {
        return findCurrentForWrite(scope, templateCode, false);
    }

    default Optional<SystemReportTemplateCurrentRow> findCurrentForWrite(
        TenantTableRouteService.ReportWriteScope scope, String templateCode, boolean lockPublication) {
        requireTemplateCode(templateCode);
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        SystemReportTemplateCurrentRow row;
        try { row = selectRawCurrentForWrite(scope, templateCode, lockPublication); }
        finally { scope.afterSql(); }
        if (row == null) return Optional.empty();
        if (!templateCode.equals(row.templateCode()) || row.templateName() == null
            || row.accountingStandard() == null || row.reportType() == null || row.enabled() == null
            || (row.enabled() != 0 && row.enabled() != 1) || row.lineCount() == null || row.lineCount() < 0) {
            throw invalidIdentity();
        }
        return Optional.of(row);
    }

    default Optional<SystemReportTemplateCurrentRow> findCurrentForSystemWrite(
        TenantTableRouteService.SystemReportTemplateWriteScope scope, String templateCode) {
        requireTemplateCode(templateCode);
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        SystemReportTemplateCurrentRow row;
        try { row = selectRawCurrentForSystemWrite(scope, templateCode); }
        finally { scope.afterSql(); }
        if (row == null) return Optional.empty();
        if (!templateCode.equals(row.templateCode()) || row.templateName() == null
            || row.accountingStandard() == null || row.reportType() == null || row.enabled() == null
            || (row.enabled() != 0 && row.enabled() != 1) || row.lineCount() == null || row.lineCount() < 0) {
            throw invalidIdentity();
        }
        return Optional.of(row);
    }

    default Optional<SystemReportTemplateCurrentRow> findCurrentForInitialization(
        TenantTableRouteService.ReportInitializationScope scope, String sourceTemplateCode) {
        requireTemplateCode(sourceTemplateCode);
        if (scope == null || !sourceTemplateCode.equals(scope.getSourceTemplateCode())) throw invalidIdentity();
        scope.beforeSql();
        SystemReportTemplateCurrentRow row;
        try { row = selectRawCurrentForInitialization(scope, sourceTemplateCode); }
        finally { scope.afterSql(); }
        if (row == null) return Optional.empty();
        if (!sourceTemplateCode.equals(row.templateCode()) || row.templateName() == null
            || row.accountingStandard() == null || row.reportType() == null || row.enabled() == null
            || (row.enabled() != 0 && row.enabled() != 1) || row.lineCount() == null || row.lineCount() < 0) {
            throw invalidIdentity();
        }
        return Optional.of(row);
    }

    default List<SystemReportTemplateLineRow> findLines(String templateCode) {
        requireTemplateCode(templateCode);
        List<SystemReportTemplateLineRow> rows = selectRawLines(templateCode);
        if (rows == null) throw invalidIdentity();
        return rows.stream().map(row -> {
            if (row == null || !templateCode.equals(row.templateCode())) throw invalidIdentity();
            return row;
        }).toList();
    }

    default List<SystemReportTemplateLineRow> findLinesForRead(
        TenantTableRouteService.ReportReadScope scope, String templateCode) {
        requireTemplateCode(templateCode);
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        TenantTableRouteService.ReportReadScope.requireForSql(scope);
        List<SystemReportTemplateLineRow> rows = selectRawLinesForRead(scope, templateCode);
        scope.afterSql();
        if (rows == null) throw invalidIdentity();
        return rows.stream().map(row -> {
            if (row == null || !templateCode.equals(row.templateCode())) throw invalidIdentity();
            return row;
        }).toList();
    }

    default List<SystemReportTemplateLineRow> findLinesForWrite(
        TenantTableRouteService.ReportWriteScope scope, String templateCode) {
        requireTemplateCode(templateCode);
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        List<SystemReportTemplateLineRow> rows = selectRawLinesForWrite(scope, templateCode);
        scope.afterSql();
        if (rows == null) throw invalidIdentity();
        return rows.stream().map(row -> {
            if (row == null || !templateCode.equals(row.templateCode())) throw invalidIdentity();
            return row;
        }).toList();
    }

    default List<SystemReportTemplateLineRow> findLinesForSystemWrite(
        TenantTableRouteService.SystemReportTemplateWriteScope scope, String templateCode) {
        requireTemplateCode(templateCode);
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        List<SystemReportTemplateLineRow> rows;
        try { rows = selectRawLinesForSystemWrite(scope, templateCode); }
        finally { scope.afterSql(); }
        if (rows == null) throw invalidIdentity();
        return rows.stream().map(row -> {
            if (row == null || !templateCode.equals(row.templateCode())) throw invalidIdentity();
            return row;
        }).toList();
    }

    default List<SystemReportTemplateLineRow> findLinesForInitialization(
        TenantTableRouteService.ReportInitializationScope scope, String sourceTemplateCode) {
        requireTemplateCode(sourceTemplateCode);
        if (scope == null || !sourceTemplateCode.equals(scope.getSourceTemplateCode())) throw invalidIdentity();
        scope.beforeSql();
        List<SystemReportTemplateLineRow> rows;
        try { rows = selectRawLinesForInitialization(scope, sourceTemplateCode); }
        finally { scope.afterSql(); }
        if (rows == null) throw invalidIdentity();
        return rows.stream().map(row -> {
            if (row == null || !sourceTemplateCode.equals(row.templateCode())) throw invalidIdentity();
            return row;
        }).toList();
    }

    private static void requireTemplateCode(String value) {
        if (value == null || value.isBlank() || value.codePointCount(0, value.length()) > 128) throw invalidIdentity();
    }

    private static IllegalArgumentException invalidIdentity() {
        return new IllegalArgumentException("公共报表模板当前配置引用不符合身份约束");
    }
}
