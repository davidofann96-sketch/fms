package com.fms.report;

import com.fms.tenant.TenantTableRouteService;

import org.apache.ibatis.annotations.DeleteProvider;
import org.apache.ibatis.annotations.InsertProvider;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.UpdateProvider;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.Delete;
import java.util.List;

/** 公共当前配置内部映射；只从同一完整版本快照构造写入事实。 */
@Mapper
interface SystemReportTemplateConfigurationMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$SystemReportTemplateWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('platform_system_report_template'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('platform_system_report_template'))"/>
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
    int insertRawCurrentForSystemWrite(
        @Param("scope") TenantTableRouteService.SystemReportTemplateWriteScope scope,
        @Param("row") SystemReportTemplateCurrentRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$SystemReportTemplateWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('platform_system_report_template'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('platform_system_report_template'))"/>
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
    int updateRawCurrentForSystemWrite(
        @Param("scope") TenantTableRouteService.SystemReportTemplateWriteScope scope,
        @Param("row") SystemReportTemplateCurrentRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$SystemReportTemplateWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('platform_system_report_template_line'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('platform_system_report_template_line'))"/>
        DELETE FROM `${table}` WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        </script>
        """)
    int deleteRawCurrentLinesForSystemWrite(
        @Param("scope") TenantTableRouteService.SystemReportTemplateWriteScope scope,
        @Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$SystemReportTemplateWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('platform_system_report_template_line'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('platform_system_report_template_line'))"/>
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
    int insertRawCurrentLineForSystemWrite(
        @Param("scope") TenantTableRouteService.SystemReportTemplateWriteScope scope,
        @Param("row") SystemReportTemplateLineRow row);

    default int insertCurrentForSystemWrite(
        TenantTableRouteService.SystemReportTemplateWriteScope scope, SystemReportTemplateCurrentRow row) {
        scope.beforeSql();
        try { return insertRawCurrentForSystemWrite(scope, row); }
        finally { scope.afterSql(); }
    }

    default int updateCurrentForSystemWrite(
        TenantTableRouteService.SystemReportTemplateWriteScope scope, SystemReportTemplateCurrentRow row) {
        scope.beforeSql();
        try { return updateRawCurrentForSystemWrite(scope, row); }
        finally { scope.afterSql(); }
    }

    default int deleteCurrentLinesForSystemWrite(
        TenantTableRouteService.SystemReportTemplateWriteScope scope, String templateCode) {
        scope.beforeSql();
        try { return deleteRawCurrentLinesForSystemWrite(scope, templateCode); }
        finally { scope.afterSql(); }
    }

    default int insertCurrentLineForSystemWrite(
        TenantTableRouteService.SystemReportTemplateWriteScope scope, SystemReportTemplateLineRow row) {
        scope.beforeSql();
        try { return insertRawCurrentLineForSystemWrite(scope, row); }
        finally { scope.afterSql(); }
    }

    @InsertProvider(type = SystemReportTemplateConfigurationSqlProvider.class, method = "insertCurrent")
    int insertCurrent(@Param("row") ReportTemplateVersionRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT template_code FROM `platform_system_report_template_version` WHERE template_code=#{templateCode} FOR UPDATE")
    List<String> lockExistingVersionOwners(@Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$SystemReportTemplateWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template_version'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template_version'))"/>
        SELECT template_code FROM `${table}` WHERE template_code=#{templateCode} FOR UPDATE
        </script>
        """)
    List<String> selectRawExistingVersionOwnersForSystemWrite(
        @Param("scope") TenantTableRouteService.SystemReportTemplateWriteScope scope,
        @Param("templateCode") String templateCode);

    default List<String> lockExistingVersionOwnersForSystemWrite(
        TenantTableRouteService.SystemReportTemplateWriteScope scope, String templateCode) {
        if (scope == null || templateCode == null || templateCode.isBlank()) {
            throw new IllegalArgumentException("公共报表模板版本孤儿检查身份无效");
        }
        scope.beforeSql();
        try { return selectRawExistingVersionOwnersForSystemWrite(scope, templateCode); }
        finally { scope.afterSql(); }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT template_code FROM `platform_system_report_template_line` WHERE template_code=#{templateCode} FOR UPDATE")
    List<String> lockExistingLineOwners(@Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$SystemReportTemplateWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template_line'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template_line'))"/>
        SELECT template_code FROM `${table}` WHERE template_code=#{templateCode} FOR UPDATE
        </script>
        """)
    List<String> selectRawExistingLineOwnersForSystemWrite(
        @Param("scope") TenantTableRouteService.SystemReportTemplateWriteScope scope,
        @Param("templateCode") String templateCode);

    default List<String> lockExistingLineOwnersForSystemWrite(
        TenantTableRouteService.SystemReportTemplateWriteScope scope, String templateCode) {
        if (scope == null || templateCode == null || templateCode.isBlank()) {
            throw new IllegalArgumentException("公共报表模板项目行孤儿检查身份无效");
        }
        scope.beforeSql();
        try { return selectRawExistingLineOwnersForSystemWrite(scope, templateCode); }
        finally { scope.afterSql(); }
    }

    @UpdateProvider(type = SystemReportTemplateConfigurationSqlProvider.class, method = "updateCurrent")
    int updateCurrent(@Param("row") ReportTemplateVersionRow row);

    @DeleteProvider(type = SystemReportTemplateConfigurationSqlProvider.class, method = "deleteLines")
    int deleteCurrentLines(@Param("row") ReportTemplateVersionRow row);

    @InsertProvider(type = SystemReportTemplateConfigurationSqlProvider.class, method = "insertLine")
    int insertCurrentLine(@Param("row") ReportTemplateVersionRow row, @Param("lineIndex") int lineIndex);
}
