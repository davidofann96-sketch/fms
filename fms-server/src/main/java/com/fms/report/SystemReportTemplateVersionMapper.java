package com.fms.report;

import com.fms.tenant.TenantTableRouteService;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.InsertProvider;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 公共模板版本内部映射；业务接入、权限和整体保存事务仍须同批落实。 */
@Mapper
interface SystemReportTemplateVersionMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT " + SystemReportTemplateVersionSqlProvider.COLUMNS + """
        FROM `platform_system_report_template_version`
        WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        ORDER BY version_code
        """)
    List<ReportTemplateVersionRow> selectRawVersions(@Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT " + SystemReportTemplateVersionSqlProvider.COLUMNS + """
        FROM `platform_system_report_template_version`
        WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
          AND version_code=#{versionCode} AND BINARY version_code=BINARY #{versionCode}
        """)
    ReportTemplateVersionRow selectRawVersion(@Param("templateCode") String templateCode,
        @Param("versionCode") String versionCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT " + SystemReportTemplateVersionSqlProvider.COLUMNS + """
        FROM `${scope.platformSystemReportTemplateVersionTable}`
        WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
          AND version_code=#{versionCode} AND BINARY version_code=BINARY #{versionCode}
        """)
    ReportTemplateVersionRow selectRawVersionForReportRead(
        @Param("scope") TenantTableRouteService.ReportReadScope scope,
        @Param("templateCode") String templateCode, @Param("versionCode") String versionCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template_version'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template_version'))"/>
        SELECT
        """ + SystemReportTemplateVersionSqlProvider.COLUMNS + """
        FROM `${table}`
        WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
          AND version_code=#{versionCode} AND BINARY version_code=BINARY #{versionCode}
        </script>
        """)
    ReportTemplateVersionRow selectRawVersionForEnterpriseCopy(
        @Param("scope") TenantTableRouteService.ReportWriteScope scope,
        @Param("templateCode") String templateCode, @Param("versionCode") String versionCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportInitializationScope@requireForSourceSql(scope, sourceTemplateCode, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template_version'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template_version'))"/>
        SELECT
        """ + SystemReportTemplateVersionSqlProvider.COLUMNS + """
        FROM `${table}` WHERE template_code=#{sourceTemplateCode} AND BINARY template_code=BINARY #{sourceTemplateCode}
          AND version_code=#{versionCode} AND BINARY version_code=BINARY #{versionCode}
        </script>
        """)
    ReportTemplateVersionRow selectRawVersionForInitialization(
        @Param("scope") TenantTableRouteService.ReportInitializationScope scope,
        @Param("sourceTemplateCode") String sourceTemplateCode, @Param("versionCode") String versionCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT template_code, current_version FROM `platform_system_report_template`
        WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        FOR UPDATE
        """)
    ReportTemplateVersionReference selectRawCurrentReference(@Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$SystemReportTemplateWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template'))"/>
        SELECT template_code, current_version FROM `${table}`
        WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode} FOR UPDATE
        </script>
        """)
    ReportTemplateVersionReference selectRawCurrentReferenceForSystemWrite(
        @Param("scope") TenantTableRouteService.SystemReportTemplateWriteScope scope,
        @Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$SystemReportTemplateWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template_version'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template_version'))"/>
        SELECT
        """ + SystemReportTemplateVersionSqlProvider.COLUMNS + """
        FROM `${table}` WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        <if test="versionCode != null">
          AND version_code=#{versionCode} AND BINARY version_code=BINARY #{versionCode}
        </if>
        ORDER BY BINARY version_code
        </script>
        """)
    List<ReportTemplateVersionRow> selectRawVersionsForSystemWrite(
        @Param("scope") TenantTableRouteService.SystemReportTemplateWriteScope scope,
        @Param("templateCode") String templateCode, @Param("versionCode") String versionCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$SystemReportTemplateWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template_version'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_report_template_version'))"/>
        SELECT version_code FROM `${table}`
        WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        </script>
        """)
    List<String> selectVersionCodesForPublicationPlan(@Param("scope") TenantTableRouteService.SystemReportTemplateWriteScope scope,
        @Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$SystemReportTemplateWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('platform_system_report_template_version'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('platform_system_report_template_version'))"/>
        INSERT INTO `${table}` (""" + SystemReportTemplateVersionSqlProvider.COLUMNS + """
        )
        VALUES (#{row.templateCode,jdbcType=VARCHAR},#{row.versionCode,jdbcType=VARCHAR},
          #{row.configurationState,jdbcType=VARCHAR},#{row.versionOrigin,jdbcType=VARCHAR},
          #{row.missingFieldsJson,jdbcType=LONGVARCHAR},#{row.originalPayloadJson,jdbcType=LONGVARCHAR},
          #{row.originalPayloadSha256,jdbcType=VARCHAR},#{row.templateMetadataJson,jdbcType=LONGVARCHAR},
          #{row.linesJson,jdbcType=LONGVARCHAR},#{row.visibleColumnsJson,jdbcType=LONGVARCHAR},
          #{row.subjectVersionCode,jdbcType=VARCHAR},#{row.originalPublishedAtIso,jdbcType=VARCHAR},
          #{row.reason,jdbcType=LONGVARCHAR},#{row.operatorName,jdbcType=VARCHAR},
          #{row.changeSummary,jdbcType=LONGVARCHAR},#{row.contentSha256,jdbcType=VARCHAR})
        </script>
        """)
    int insertRawForSystemWrite(
        @Param("scope") TenantTableRouteService.SystemReportTemplateWriteScope scope,
        @Param("row") ReportTemplateVersionRow row);

    @InsertProvider(type = SystemReportTemplateVersionSqlProvider.class, method = "insert")
    int append(@Param("row") ReportTemplateVersionRow row);

    default List<ReportTemplateVersionRow> findVersions(String templateCode) {
        requireTemplateCode(templateCode);
        List<ReportTemplateVersionRow> rows = selectRawVersions(templateCode);
        if (rows == null) throw invalidIdentity();
        return rows.stream().map(row -> checked(row, templateCode, null)).toList();
    }

    default Optional<ReportTemplateVersionRow> findVersion(String templateCode, String versionCode) {
        requireTemplateCode(templateCode);
        requireVersionCode(versionCode);
        ReportTemplateVersionRow row = selectRawVersion(templateCode, versionCode);
        return row == null ? Optional.empty() : Optional.of(checked(row, templateCode, versionCode));
    }

    default Optional<ReportTemplateVersionRow> findVersionForReportRead(
        TenantTableRouteService.ReportReadScope scope, String templateCode, String versionCode) {
        requireTemplateCode(templateCode);
        requireVersionCode(versionCode);
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        TenantTableRouteService.ReportReadScope.requireForSql(scope);
        ReportTemplateVersionRow row = selectRawVersionForReportRead(scope, templateCode, versionCode);
        scope.afterSql();
        return row == null ? Optional.empty() : Optional.of(checked(row, templateCode, versionCode));
    }

    default Optional<ReportTemplateVersionRow> findVersionForEnterpriseCopy(
        TenantTableRouteService.ReportWriteScope scope, String templateCode, String versionCode) {
        requireTemplateCode(templateCode);
        requireVersionCode(versionCode);
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        ReportTemplateVersionRow row;
        try { row = selectRawVersionForEnterpriseCopy(scope, templateCode, versionCode); }
        finally { scope.afterSql(); }
        return row == null ? Optional.empty() : Optional.of(checked(row, templateCode, versionCode));
    }

    default Optional<ReportTemplateVersionRow> findVersionForInitialization(
        TenantTableRouteService.ReportInitializationScope scope, String sourceTemplateCode, String versionCode) {
        requireTemplateCode(sourceTemplateCode);
        requireVersionCode(versionCode);
        if (scope == null || !sourceTemplateCode.equals(scope.getSourceTemplateCode())) throw invalidIdentity();
        scope.beforeSql();
        ReportTemplateVersionRow row;
        try { row = selectRawVersionForInitialization(scope, sourceTemplateCode, versionCode); }
        finally { scope.afterSql(); }
        return row == null ? Optional.empty() : Optional.of(checked(row, sourceTemplateCode, versionCode));
    }

    default Optional<ReportTemplateVersionReference> lockCurrentReference(String templateCode) {
        requireTemplateCode(templateCode);
        ReportTemplateVersionReference reference = selectRawCurrentReference(templateCode);
        if (reference == null) return Optional.empty();
        if (!templateCode.equals(reference.templateCode())) throw invalidIdentity();
        if (reference.currentVersion() != null) requireVersionCode(reference.currentVersion());
        return Optional.of(reference);
    }

    default Optional<ReportTemplateVersionReference> lockCurrentReferenceForSystemWrite(
        TenantTableRouteService.SystemReportTemplateWriteScope scope, String templateCode) {
        requireTemplateCode(templateCode);
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        ReportTemplateVersionReference reference;
        try { reference = selectRawCurrentReferenceForSystemWrite(scope, templateCode); }
        finally { scope.afterSql(); }
        if (reference == null) return Optional.empty();
        if (!templateCode.equals(reference.templateCode())) throw invalidIdentity();
        if (reference.currentVersion() != null) requireVersionCode(reference.currentVersion());
        return Optional.of(reference);
    }

    default List<ReportTemplateVersionRow> findVersionsForSystemWrite(
        TenantTableRouteService.SystemReportTemplateWriteScope scope, String templateCode) {
        return findScopedVersions(scope, templateCode, null);
    }

    default String planNextVersionForSystemPublication(
        TenantTableRouteService.SystemReportTemplateWriteScope scope, String templateCode) {
        requireTemplateCode(templateCode);
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        try {
            return ReportTemplateVersionCode.next(selectVersionCodesForPublicationPlan(scope, templateCode));
        } finally {
            scope.afterSql();
        }
    }

    default ReportTemplateVersionRow readCompleteVersionForWrite(
        TenantTableRouteService.SystemReportTemplateWriteScope scope, String templateCode, String versionCode) {
        requireVersionCode(versionCode);
        var rows = findScopedVersions(scope, templateCode, versionCode);
        if (rows.size() != 1 || !"COMPLETE".equals(rows.getFirst().configurationState())) throw invalidIdentity();
        return rows.getFirst();
    }

    private List<ReportTemplateVersionRow> findScopedVersions(
        TenantTableRouteService.SystemReportTemplateWriteScope scope, String templateCode, String versionCode) {
        requireTemplateCode(templateCode);
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        List<ReportTemplateVersionRow> rows;
        try { rows = selectRawVersionsForSystemWrite(scope, templateCode, versionCode); }
        finally { scope.afterSql(); }
        if (rows == null) throw invalidIdentity();
        return rows.stream().map(row -> checked(row, templateCode, versionCode)).toList();
    }

    default int appendForSystemWrite(
        TenantTableRouteService.SystemReportTemplateWriteScope scope, ReportTemplateVersionRow row) {
        if (scope == null || row == null) throw invalidIdentity();
        ReportTemplateVersionIntegrity.requireComplete(ReportTemplateVersionIntegrity.Scope.SYSTEM, row);
        scope.beforeSql();
        try { return insertRawForSystemWrite(scope, row); }
        finally { scope.afterSql(); }
    }

    private static ReportTemplateVersionRow checked(ReportTemplateVersionRow row, String templateCode, String versionCode) {
        ReportTemplateVersionIntegrity.validate(ReportTemplateVersionIntegrity.Scope.SYSTEM, row);
        if (!templateCode.equals(row.templateCode()) || (versionCode != null && !versionCode.equals(row.versionCode()))) {
            throw invalidIdentity();
        }
        return row;
    }

    private static void requireTemplateCode(String value) {
        if (value == null || value.isBlank() || value.codePointCount(0, value.length()) > 128) throw invalidIdentity();
    }

    private static void requireVersionCode(String value) {
        if (value == null || value.length() > 64 || !value.matches("v[1-9][0-9]*")) throw invalidIdentity();
    }

    private static IllegalArgumentException invalidIdentity() {
        return new IllegalArgumentException("公共报表模板版本引用不符合身份约束");
    }
}
