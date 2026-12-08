package com.fms.report;

import com.fms.subject.AccountingSubjectMapper.ReportTemplateSubjectFact;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.ReportReadScope;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Delete;

/** 企业报表当前配置只读映射；表名仅来自当前企业的受控读取作用域。 */
@Mapper
interface EnterpriseReportTemplateCurrentMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="config" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('tenant_config')"/>
        SELECT accounting_standard FROM `${scope.getTable(config)}` WHERE id=1
        </script>
        """)
    String selectAccountingStandardForPresetList(@Param("scope") ReportReadScope scope);

    default String accountingStandardForPresetList(ReportReadScope scope) {
        scope.beforeSql();
        ReportReadScope.requireForSql(scope, BusinessTableAccess.select("tenant_config"));
        try { return selectAccountingStandardForPresetList(scope); }
        finally { scope.afterSql(); }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="yearBinding" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_version')"/>
        <bind name="version" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        <bind name="subject" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject')"/>
        SELECT s.year, s.version_code AS versionCode, s.subject_code AS subjectCode, s.parent_code AS parentCode,
               s.subject_name AS subjectName, s.category, s.direction, s.level, s.enabled, s.leaf,
               (SELECT COUNT(*) FROM `${scope.getTable(version)}` i
                 WHERE BINARY i.version_code=BINARY s.version_code) AS versionIdentityCount
        FROM `${scope.getTable(yearBinding)}` y
        JOIN `${scope.getTable(version)}` v ON BINARY v.version_code=BINARY y.version_code
        JOIN `${scope.getTable(subject)}` s ON s.year=v.origin_year AND BINARY s.version_code=BINARY v.version_code
        WHERE y.year=#{year} AND y.active_year=y.year AND y.status='启用' AND BINARY v.lifecycle_status='ACTIVE'
        ORDER BY BINARY s.subject_code
        </script>
        """)
    List<ReportTemplateSubjectFact> selectActiveSubjectsForPresetList(@Param("scope") ReportReadScope scope,
        @Param("year") int year);

    default List<ReportTemplateSubjectFact> activeSubjectsForPresetList(ReportReadScope scope, int year) {
        scope.beforeSql();
        ReportReadScope.requireForSql(scope, BusinessTableAccess.select("accounting_subject_year_version"),
            BusinessTableAccess.select("accounting_subject_version"), BusinessTableAccess.select("accounting_subject"));
        try { return selectActiveSubjectsForPresetList(scope, year); }
        finally { scope.afterSql(); }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('tenant_config'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('tenant_config'))"/>
        SELECT accounting_standard FROM `${table}` WHERE id=1 FOR SHARE
        </script>
        """)
    String selectAccountingStandardForPresetCopy(@Param("scope") TenantTableRouteService.ReportWriteScope scope);

    default String accountingStandardForPresetCopy(TenantTableRouteService.ReportWriteScope scope) {
        scope.beforeSql();
        try { return selectAccountingStandardForPresetCopy(scope); }
        finally { scope.afterSql(); }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('report_template'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('report_template'))"/>
        INSERT INTO `${table}`
          (template_code,template_name,accounting_standard,report_type,source,source_template_code,
           enabled,line_count,publish_status,subject_version_code,current_version,visible_columns_json,original_updated_at_iso)
        VALUES (#{row.templateCode,jdbcType=VARCHAR},#{row.templateName,jdbcType=VARCHAR},
          #{row.accountingStandard,jdbcType=VARCHAR},#{row.reportType,jdbcType=VARCHAR},
          #{row.source,jdbcType=VARCHAR},#{row.sourceTemplateCode,jdbcType=VARCHAR},
          #{row.enabled,jdbcType=INTEGER},#{row.lineCount,jdbcType=BIGINT},#{row.publishStatus,jdbcType=VARCHAR},
          #{row.subjectVersionCode,jdbcType=VARCHAR},#{row.currentVersion,jdbcType=VARCHAR},
          #{row.visibleColumnsJson,jdbcType=LONGVARCHAR},#{row.originalUpdatedAtIso,jdbcType=VARCHAR})
        </script>
        """)
    int insertRawCurrentForWrite(@Param("scope") TenantTableRouteService.ReportWriteScope scope,
        @Param("row") EnterpriseReportTemplateCurrentRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportInitializationScope@requireForTargetWriteSql(scope, row.templateCode, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('report_template'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('report_template'))"/>
        INSERT INTO `${table}`
          (template_code,template_name,accounting_standard,report_type,source,source_template_code,
           enabled,line_count,publish_status,subject_version_code,current_version,visible_columns_json,original_updated_at_iso)
        VALUES (#{row.templateCode,jdbcType=VARCHAR},#{row.templateName,jdbcType=VARCHAR},
          #{row.accountingStandard,jdbcType=VARCHAR},#{row.reportType,jdbcType=VARCHAR},
          #{row.source,jdbcType=VARCHAR},#{row.sourceTemplateCode,jdbcType=VARCHAR},
          #{row.enabled,jdbcType=INTEGER},#{row.lineCount,jdbcType=BIGINT},#{row.publishStatus,jdbcType=VARCHAR},
          #{row.subjectVersionCode,jdbcType=VARCHAR},#{row.currentVersion,jdbcType=VARCHAR},
          #{row.visibleColumnsJson,jdbcType=LONGVARCHAR},#{row.originalUpdatedAtIso,jdbcType=VARCHAR})
        </script>
        """)
    int insertRawCurrentForInitialization(@Param("scope") TenantTableRouteService.ReportInitializationScope scope,
        @Param("row") EnterpriseReportTemplateCurrentRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('report_template'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('report_template'))"/>
        UPDATE `${table}` SET template_name=#{row.templateName,jdbcType=VARCHAR},
          accounting_standard=#{row.accountingStandard,jdbcType=VARCHAR},report_type=#{row.reportType,jdbcType=VARCHAR},
          source=#{row.source,jdbcType=VARCHAR},source_template_code=#{row.sourceTemplateCode,jdbcType=VARCHAR},
          enabled=#{row.enabled,jdbcType=INTEGER},line_count=#{row.lineCount,jdbcType=BIGINT},
          publish_status=#{row.publishStatus,jdbcType=VARCHAR},subject_version_code=#{row.subjectVersionCode,jdbcType=VARCHAR},
          current_version=#{row.currentVersion,jdbcType=VARCHAR},visible_columns_json=#{row.visibleColumnsJson,jdbcType=LONGVARCHAR},
          original_updated_at_iso=#{row.originalUpdatedAtIso,jdbcType=VARCHAR}
        WHERE template_code=#{row.templateCode} AND BINARY template_code=BINARY #{row.templateCode}
        </script>
        """)
    int updateRawCurrentForWrite(@Param("scope") TenantTableRouteService.ReportWriteScope scope,
        @Param("row") EnterpriseReportTemplateCurrentRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportInitializationScope@requireForTargetWriteSql(scope, row.templateCode, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('report_template'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('report_template'))"/>
        UPDATE `${table}` SET template_name=#{row.templateName,jdbcType=VARCHAR},
          accounting_standard=#{row.accountingStandard,jdbcType=VARCHAR},report_type=#{row.reportType,jdbcType=VARCHAR},
          source=#{row.source,jdbcType=VARCHAR},source_template_code=#{row.sourceTemplateCode,jdbcType=VARCHAR},
          enabled=#{row.enabled,jdbcType=INTEGER},line_count=#{row.lineCount,jdbcType=BIGINT},
          publish_status=#{row.publishStatus,jdbcType=VARCHAR},subject_version_code=#{row.subjectVersionCode,jdbcType=VARCHAR},
          current_version=#{row.currentVersion,jdbcType=VARCHAR},visible_columns_json=#{row.visibleColumnsJson,jdbcType=LONGVARCHAR},
          original_updated_at_iso=#{row.originalUpdatedAtIso,jdbcType=VARCHAR}
        WHERE template_code=#{scope.targetTemplateCode} AND BINARY template_code=BINARY #{scope.targetTemplateCode}
        </script>
        """)
    int updateRawCurrentForInitialization(@Param("scope") TenantTableRouteService.ReportInitializationScope scope,
        @Param("row") EnterpriseReportTemplateCurrentRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('report_template_line'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('report_template_line'))"/>
        DELETE FROM `${table}` WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        </script>
        """)
    int deleteRawLinesForWrite(@Param("scope") TenantTableRouteService.ReportWriteScope scope,
        @Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('report_generation_rule'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('report_generation_rule'))"/>
        DELETE FROM `${table}` WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        </script>
        """)
    int deleteRawGenerationRulesForWrite(@Param("scope") TenantTableRouteService.ReportWriteScope scope,
        @Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('report_template'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('report_template'))"/>
        DELETE FROM `${table}` WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        </script>
        """)
    int deleteRawCurrentForWrite(@Param("scope") TenantTableRouteService.ReportWriteScope scope,
        @Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('report_template_line'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('report_template_line'))"/>
        INSERT INTO `${table}`
          (template_code,item_key,line_no,item_code,item_name,item_type,display_type,display_format,
           indent_level,bold,visible,remark,source_subjects_json,source_subject_mappings_json,formula)
        VALUES (#{row.templateCode,jdbcType=VARCHAR},#{row.itemKey,jdbcType=VARCHAR},#{row.lineNo,jdbcType=INTEGER},
          #{row.itemCode,jdbcType=VARCHAR},#{row.itemName,jdbcType=VARCHAR},#{row.itemType,jdbcType=VARCHAR},
          #{row.displayType,jdbcType=VARCHAR},#{row.displayFormat,jdbcType=VARCHAR},#{row.indentLevel,jdbcType=INTEGER},
          #{row.bold,jdbcType=INTEGER},#{row.visible,jdbcType=INTEGER},#{row.remark,jdbcType=LONGVARCHAR},
          CAST(#{row.sourceSubjectsJson,jdbcType=LONGVARCHAR} AS JSON),
          CAST(#{row.sourceSubjectMappingsJson,jdbcType=LONGVARCHAR} AS JSON),#{row.formula,jdbcType=LONGVARCHAR})
        </script>
        """)
    int insertRawLineForWrite(@Param("scope") TenantTableRouteService.ReportWriteScope scope,
        @Param("row") EnterpriseReportTemplateLineRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportInitializationScope@requireForTargetWriteSql(scope, row.templateCode, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('report_template_line'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('report_template_line'))"/>
        INSERT INTO `${table}`
          (template_code,item_key,line_no,item_code,item_name,item_type,display_type,display_format,
           indent_level,bold,visible,remark,source_subjects_json,source_subject_mappings_json,formula)
        VALUES (#{row.templateCode,jdbcType=VARCHAR},#{row.itemKey,jdbcType=VARCHAR},#{row.lineNo,jdbcType=INTEGER},
          #{row.itemCode,jdbcType=VARCHAR},#{row.itemName,jdbcType=VARCHAR},#{row.itemType,jdbcType=VARCHAR},
          #{row.displayType,jdbcType=VARCHAR},#{row.displayFormat,jdbcType=VARCHAR},#{row.indentLevel,jdbcType=INTEGER},
          #{row.bold,jdbcType=INTEGER},#{row.visible,jdbcType=INTEGER},#{row.remark,jdbcType=LONGVARCHAR},
          CAST(#{row.sourceSubjectsJson,jdbcType=LONGVARCHAR} AS JSON),
          CAST(#{row.sourceSubjectMappingsJson,jdbcType=LONGVARCHAR} AS JSON),#{row.formula,jdbcType=LONGVARCHAR})
        </script>
        """)
    int insertRawLineForInitialization(@Param("scope") TenantTableRouteService.ReportInitializationScope scope,
        @Param("row") EnterpriseReportTemplateLineRow row);

    default int insertCurrentForInitialization(TenantTableRouteService.ReportInitializationScope scope,
        EnterpriseReportTemplateCurrentRow row) {
        if (scope == null || row == null || row.templateCode() == null
            || !row.templateCode().equals(scope.getTargetTemplateCode())) throw invalidIdentity();
        scope.beforeSql();
        try { return insertRawCurrentForInitialization(scope, row); }
        finally { scope.afterSql(); }
    }

    default int updateCurrentForInitialization(TenantTableRouteService.ReportInitializationScope scope,
        EnterpriseReportTemplateCurrentRow row) {
        if (scope == null || row == null || row.templateCode() == null
            || !row.templateCode().equals(scope.getTargetTemplateCode())) throw invalidIdentity();
        scope.beforeSql();
        try { return updateRawCurrentForInitialization(scope, row); }
        finally { scope.afterSql(); }
    }

    default int insertLineForInitialization(TenantTableRouteService.ReportInitializationScope scope,
        EnterpriseReportTemplateLineRow row) {
        if (scope == null || row == null || row.templateCode() == null
            || !row.templateCode().equals(scope.getTargetTemplateCode())) throw invalidIdentity();
        scope.beforeSql();
        try { return insertRawLineForInitialization(scope, row); }
        finally { scope.afterSql(); }
    }

    default int insertCurrentForWrite(TenantTableRouteService.ReportWriteScope scope,
        EnterpriseReportTemplateCurrentRow row) {
        scope.beforeSql();
        try { return insertRawCurrentForWrite(scope, row); }
        finally { scope.afterSql(); }
    }

    default int updateCurrentForWrite(TenantTableRouteService.ReportWriteScope scope,
        EnterpriseReportTemplateCurrentRow row) {
        scope.beforeSql();
        try { return updateRawCurrentForWrite(scope, row); }
        finally { scope.afterSql(); }
    }

    default int deleteLinesForWrite(TenantTableRouteService.ReportWriteScope scope, String templateCode) {
        scope.beforeSql();
        try { return deleteRawLinesForWrite(scope, templateCode); }
        finally { scope.afterSql(); }
    }

    default int deleteGenerationRulesForWrite(TenantTableRouteService.ReportWriteScope scope, String templateCode) {
        if (scope == null || templateCode == null || templateCode.isBlank()) throw invalidIdentity();
        scope.beforeSql();
        try { return deleteRawGenerationRulesForWrite(scope, templateCode); }
        finally { scope.afterSql(); }
    }

    default int deleteCurrentForWrite(TenantTableRouteService.ReportWriteScope scope, String templateCode) {
        if (scope == null || templateCode == null || templateCode.isBlank()) throw invalidIdentity();
        scope.beforeSql();
        int affected;
        try { affected = deleteRawCurrentForWrite(scope, templateCode); }
        finally { scope.afterSql(); }
        if (affected != 1) throw invalidIdentity();
        return affected;
    }

    default int insertLineForWrite(TenantTableRouteService.ReportWriteScope scope,
        EnterpriseReportTemplateLineRow row) {
        scope.beforeSql();
        try { return insertRawLineForWrite(scope, row); }
        finally { scope.afterSql(); }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT template_code AS templateCode, template_name AS templateName,
          accounting_standard AS accountingStandard, report_type AS reportType,
          source, source_template_code AS sourceTemplateCode, enabled,
          line_count AS lineCount, publish_status AS publishStatus,
          subject_version_code AS subjectVersionCode, current_version AS currentVersion,
          visible_columns_json AS visibleColumnsJson, original_updated_at_iso AS originalUpdatedAtIso
        FROM `${scope.reportTemplateTable}`
        ORDER BY BINARY template_code
        """)
    List<EnterpriseReportTemplateCurrentRow> selectRawCurrentTemplates(
        @Param("scope") TenantTableRouteService.ReportReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT template_code AS templateCode, item_key AS itemKey, line_no AS lineNo,
          item_code AS itemCode, item_name AS itemName, item_type AS itemType,
          display_type AS displayType, display_format AS displayFormat, indent_level AS indentLevel,
          bold, visible, remark, source_subjects_json AS sourceSubjectsJson,
          source_subject_mappings_json AS sourceSubjectMappingsJson, formula
        FROM `${scope.reportTemplateLineTable}`
        WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        ORDER BY line_no, item_key
        """)
    List<EnterpriseReportTemplateLineRow> selectRawLines(
        @Param("scope") TenantTableRouteService.ReportReadScope scope,
        @Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_template'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_template'))"/>
        SELECT template_code AS templateCode, template_name AS templateName,
          accounting_standard AS accountingStandard, report_type AS reportType,
          source, source_template_code AS sourceTemplateCode, enabled,
          line_count AS lineCount, publish_status AS publishStatus,
          subject_version_code AS subjectVersionCode, current_version AS currentVersion,
          visible_columns_json AS visibleColumnsJson, original_updated_at_iso AS originalUpdatedAtIso
        FROM `${table}` WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        </script>
        """)
    EnterpriseReportTemplateCurrentRow selectRawCurrentTemplateForWrite(
        @Param("scope") TenantTableRouteService.ReportWriteScope scope,
        @Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_template'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_template'))"/>
        SELECT template_code AS templateCode, template_name AS templateName,
          accounting_standard AS accountingStandard, report_type AS reportType,
          source, source_template_code AS sourceTemplateCode, enabled,
          line_count AS lineCount, publish_status AS publishStatus,
          subject_version_code AS subjectVersionCode, current_version AS currentVersion,
          visible_columns_json AS visibleColumnsJson, original_updated_at_iso AS originalUpdatedAtIso
        FROM `${table}` ORDER BY BINARY template_code
        </script>
        """)
    List<EnterpriseReportTemplateCurrentRow> selectRawCurrentTemplatesForWrite(
        @Param("scope") TenantTableRouteService.ReportWriteScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportInitializationScope@requireForPackageReadSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_template'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_template'))"/>
        SELECT template_code AS templateCode, template_name AS templateName,
          accounting_standard AS accountingStandard, report_type AS reportType,
          source, source_template_code AS sourceTemplateCode, enabled,
          line_count AS lineCount, publish_status AS publishStatus,
          subject_version_code AS subjectVersionCode, current_version AS currentVersion,
          visible_columns_json AS visibleColumnsJson, original_updated_at_iso AS originalUpdatedAtIso
        FROM `${table}` ORDER BY BINARY template_code
        </script>
        """)
    List<EnterpriseReportTemplateCurrentRow> selectRawCurrentTemplatesForInitializationRead(
        @Param("scope") TenantTableRouteService.ReportInitializationScope scope);

    default List<EnterpriseReportTemplateCurrentRow> findCurrentTemplatesForInitializationRead(
        TenantTableRouteService.ReportInitializationScope scope) {
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        List<EnterpriseReportTemplateCurrentRow> rows;
        try { rows = selectRawCurrentTemplatesForInitializationRead(scope); }
        finally { scope.afterSql(); }
        if (rows == null) throw invalidIdentity();
        Set<String> codes = new HashSet<>();
        return rows.stream().map(row -> {
            requireInitializationCurrentRow(row, null);
            if (!codes.add(row.templateCode())) throw invalidIdentity();
            return row;
        }).toList();
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportInitializationScope@requireForTemplateReadSql(scope, templateCode, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_template'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_template'))"/>
        SELECT template_code AS templateCode, template_name AS templateName,
          accounting_standard AS accountingStandard, report_type AS reportType,
          source, source_template_code AS sourceTemplateCode, enabled,
          line_count AS lineCount, publish_status AS publishStatus,
          subject_version_code AS subjectVersionCode, current_version AS currentVersion,
          visible_columns_json AS visibleColumnsJson, original_updated_at_iso AS originalUpdatedAtIso
        FROM `${table}` WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        </script>
        """)
    EnterpriseReportTemplateCurrentRow selectRawCurrentTemplateForInitialization(
        @Param("scope") TenantTableRouteService.ReportInitializationScope scope,
        @Param("templateCode") String templateCode);

    default EnterpriseReportTemplateCurrentRow findCurrentTemplateForInitialization(
        TenantTableRouteService.ReportInitializationScope scope, String templateCode) {
        requireTemplateCode(templateCode);
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        EnterpriseReportTemplateCurrentRow row;
        try { row = selectRawCurrentTemplateForInitialization(scope, templateCode); }
        finally { scope.afterSql(); }
        if (row != null) requireInitializationCurrentRow(row, templateCode);
        return row;
    }

    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('report_template'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('report_template'))"/>
        UPDATE `${table}` SET enabled=#{enabled}
        WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    int updateRawEnabled(@Param("scope") TenantTableRouteService.ReportWriteScope scope,
        @Param("templateCode") String templateCode, @Param("enabled") int enabled);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_template_line'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_template_line'))"/>
        SELECT template_code AS templateCode, item_key AS itemKey, line_no AS lineNo,
          item_code AS itemCode, item_name AS itemName, item_type AS itemType,
          display_type AS displayType, display_format AS displayFormat, indent_level AS indentLevel,
          bold, visible, remark, source_subjects_json AS sourceSubjectsJson,
          source_subject_mappings_json AS sourceSubjectMappingsJson, formula
        FROM `${table}` WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        ORDER BY line_no, item_key
        </script>
        """)
    List<EnterpriseReportTemplateLineRow> selectRawLinesForWrite(
        @Param("scope") TenantTableRouteService.ReportWriteScope scope,
        @Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportInitializationScope@requireForTemplateReadSql(scope, templateCode, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_template_line'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_template_line'))"/>
        SELECT template_code AS templateCode, item_key AS itemKey, line_no AS lineNo,
          item_code AS itemCode, item_name AS itemName, item_type AS itemType,
          display_type AS displayType, display_format AS displayFormat, indent_level AS indentLevel,
          bold, visible, remark, source_subjects_json AS sourceSubjectsJson,
          source_subject_mappings_json AS sourceSubjectMappingsJson, formula
        FROM `${table}` WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        ORDER BY line_no, item_key
        </script>
        """)
    List<EnterpriseReportTemplateLineRow> selectRawLinesForInitialization(
        @Param("scope") TenantTableRouteService.ReportInitializationScope scope,
        @Param("templateCode") String templateCode);

    default List<EnterpriseReportTemplateLineRow> findLinesForInitialization(
        TenantTableRouteService.ReportInitializationScope scope, String templateCode) {
        requireTemplateCode(templateCode);
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        List<EnterpriseReportTemplateLineRow> rows;
        try { rows = selectRawLinesForInitialization(scope, templateCode); }
        finally { scope.afterSql(); }
        if (rows == null) throw invalidIdentity();
        Set<String> itemKeys = new HashSet<>();
        Set<Integer> lineNumbers = new HashSet<>();
        return rows.stream().map(row -> {
            if (row == null || !templateCode.equals(row.templateCode()) || row.itemKey() == null
                || row.itemKey().isBlank() || row.lineNo() == null || row.lineNo() <= 0
                || !itemKeys.add(row.itemKey()) || !lineNumbers.add(row.lineNo())) throw invalidIdentity();
            return row;
        }).toList();
    }

    default List<EnterpriseReportTemplateCurrentRow> findCurrentTemplatesForRead(
        TenantTableRouteService.ReportReadScope scope) {
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        TenantTableRouteService.ReportReadScope.requireForSql(scope);
        List<EnterpriseReportTemplateCurrentRow> rows = selectRawCurrentTemplates(scope);
        scope.afterSql();
        if (rows == null) throw invalidIdentity();
        Set<String> codes = new HashSet<>();
        return rows.stream().map(row -> {
            if (row == null || row.templateCode() == null || row.templateCode().isBlank()
                || row.templateCode().codePointCount(0, row.templateCode().length()) > 128
                || !codes.add(row.templateCode())) throw invalidIdentity();
            return row;
        }).toList();
    }

    default List<EnterpriseReportTemplateCurrentRow> findCurrentTemplatesForWrite(
        TenantTableRouteService.ReportWriteScope scope) {
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        List<EnterpriseReportTemplateCurrentRow> rows = selectRawCurrentTemplatesForWrite(scope);
        scope.afterSql();
        if (rows == null) throw invalidIdentity();
        Set<String> codes = new HashSet<>();
        return rows.stream().map(row -> {
            if (row == null || row.templateCode() == null || row.templateCode().isBlank()
                || row.templateCode().codePointCount(0, row.templateCode().length()) > 128
                || !codes.add(row.templateCode()) || row.enabled() == null
                || (row.enabled() != 0 && row.enabled() != 1) || row.lineCount() == null || row.lineCount() < 0) {
                throw invalidIdentity();
            }
            return row;
        }).toList();
    }

    default List<EnterpriseReportTemplateLineRow> findLinesForRead(
        TenantTableRouteService.ReportReadScope scope, String templateCode) {
        requireTemplateCode(templateCode);
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        TenantTableRouteService.ReportReadScope.requireForSql(scope);
        List<EnterpriseReportTemplateLineRow> rows = selectRawLines(scope, templateCode);
        scope.afterSql();
        if (rows == null) throw invalidIdentity();
        return rows.stream().map(row -> {
            if (row == null || !templateCode.equals(row.templateCode())) throw invalidIdentity();
            return row;
        }).toList();
    }

    default EnterpriseReportTemplateCurrentRow findCurrentTemplateForWrite(
        TenantTableRouteService.ReportWriteScope scope, String templateCode) {
        requireTemplateCode(templateCode);
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        EnterpriseReportTemplateCurrentRow row = selectRawCurrentTemplateForWrite(scope, templateCode);
        scope.afterSql();
        if (row != null && (!templateCode.equals(row.templateCode()) || row.templateName() == null
            || row.accountingStandard() == null || row.reportType() == null || row.enabled() == null
            || (row.enabled() != 0 && row.enabled() != 1) || row.lineCount() == null || row.lineCount() < 0)) {
            throw invalidIdentity();
        }
        return row;
    }

    default List<EnterpriseReportTemplateLineRow> findLinesForWrite(
        TenantTableRouteService.ReportWriteScope scope, String templateCode) {
        requireTemplateCode(templateCode);
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        List<EnterpriseReportTemplateLineRow> rows = selectRawLinesForWrite(scope, templateCode);
        scope.afterSql();
        if (rows == null) throw invalidIdentity();
        return rows.stream().map(row -> {
            if (row == null || !templateCode.equals(row.templateCode())) throw invalidIdentity();
            return row;
        }).toList();
    }

    default int updateEnabled(TenantTableRouteService.ReportWriteScope scope, String templateCode, int enabled) {
        requireTemplateCode(templateCode);
        if (scope == null || (enabled != 0 && enabled != 1)) throw invalidIdentity();
        scope.beforeSql();
        int affected = updateRawEnabled(scope, templateCode, enabled);
        scope.afterSql();
        if (affected == 1) return affected;
        EnterpriseReportTemplateCurrentRow saved = affected == 0
            ? findCurrentTemplateForWrite(scope, templateCode) : null;
        if (saved != null && saved.enabled() == enabled) return 1;
        throw invalidIdentity();
    }

    private static void requireTemplateCode(String value) {
        if (value == null || value.isBlank() || value.codePointCount(0, value.length()) > 128) throw invalidIdentity();
    }

    private static void requireInitializationCurrentRow(EnterpriseReportTemplateCurrentRow row, String expectedCode) {
        if (row == null || row.templateCode() == null || row.templateCode().isBlank()
            || row.templateCode().codePointCount(0, row.templateCode().length()) > 128
            || (expectedCode != null && !expectedCode.equals(row.templateCode()))
            || row.templateName() == null || row.accountingStandard() == null || row.reportType() == null
            || row.enabled() == null || (row.enabled() != 0 && row.enabled() != 1)
            || row.lineCount() == null || row.lineCount() < 0) throw invalidIdentity();
    }

    private static IllegalArgumentException invalidIdentity() {
        return new IllegalArgumentException("企业报表模板当前配置引用不符合身份约束");
    }
}
