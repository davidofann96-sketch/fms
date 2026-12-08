package com.fms.report;

import com.fms.tenant.TenantTableRouteService;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Insert;

/** 企业历史版本内部只读映射；可信能力及完整性校验不替代业务接管和迁移门禁。 */
@Mapper
interface EnterpriseReportTemplateVersionMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_template_version'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_template_version'))"/>
        SELECT template_code AS templateCode, version_code AS versionCode,
          configuration_state AS configurationState, version_origin AS versionOrigin,
          missing_fields_json AS missingFieldsJson, original_payload_json AS originalPayloadJson,
          original_payload_sha256 AS originalPayloadSha256, template_metadata_json AS templateMetadataJson,
          lines_json AS linesJson, visible_columns_json AS visibleColumnsJson,
          subject_version_code AS subjectVersionCode, original_published_at_iso AS originalPublishedAtIso,
          reason, operator_name AS operatorName, change_summary AS changeSummary, content_sha256 AS contentSha256
        FROM `${table}` WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        <if test="versionCode != null">
          AND version_code=#{versionCode} AND BINARY version_code=BINARY #{versionCode}
        </if>
        ORDER BY BINARY version_code
        </script>
        """)
    List<ReportTemplateVersionRow> selectRawVersionsForWrite(
        @Param("scope") TenantTableRouteService.ReportWriteScope scope,
        @Param("templateCode") String templateCode, @Param("versionCode") String versionCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportInitializationScope@requireForTemplateReadSql(scope, templateCode, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_template_version'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('report_template_version'))"/>
        SELECT template_code AS templateCode, version_code AS versionCode,
          configuration_state AS configurationState, version_origin AS versionOrigin,
          missing_fields_json AS missingFieldsJson, original_payload_json AS originalPayloadJson,
          original_payload_sha256 AS originalPayloadSha256, template_metadata_json AS templateMetadataJson,
          lines_json AS linesJson, visible_columns_json AS visibleColumnsJson,
          subject_version_code AS subjectVersionCode, original_published_at_iso AS originalPublishedAtIso,
          reason, operator_name AS operatorName, change_summary AS changeSummary, content_sha256 AS contentSha256
        FROM `${table}` WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        ORDER BY BINARY version_code
        </script>
        """)
    List<ReportTemplateVersionRow> selectRawVersionsForInitialization(
        @Param("scope") TenantTableRouteService.ReportInitializationScope scope,
        @Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('report_template_version'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('report_template_version'))"/>
        INSERT INTO `${table}`
          (template_code,version_code,configuration_state,version_origin,missing_fields_json,original_payload_json,
           original_payload_sha256,template_metadata_json,lines_json,visible_columns_json,subject_version_code,
           original_published_at_iso,reason,operator_name,change_summary,content_sha256)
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
    int insertRawVersionForWrite(@Param("scope") TenantTableRouteService.ReportWriteScope scope,
        @Param("row") ReportTemplateVersionRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportInitializationScope@requireForTargetWriteSql(scope, row.templateCode, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('report_template_version'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('report_template_version'))"/>
        INSERT INTO `${table}`
          (template_code,version_code,configuration_state,version_origin,missing_fields_json,original_payload_json,
           original_payload_sha256,template_metadata_json,lines_json,visible_columns_json,subject_version_code,
           original_published_at_iso,reason,operator_name,change_summary,content_sha256)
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
    int insertRawVersionForInitialization(
        @Param("scope") TenantTableRouteService.ReportInitializationScope scope,
        @Param("row") ReportTemplateVersionRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ReportWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('report_template_version'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('report_template_version'))"/>
        DELETE FROM `${table}` WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        </script>
        """)
    int deleteRawVersionsForWrite(@Param("scope") TenantTableRouteService.ReportWriteScope scope,
        @Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT template_code AS templateCode, version_code AS versionCode,
          configuration_state AS configurationState, version_origin AS versionOrigin,
          missing_fields_json AS missingFieldsJson, original_payload_json AS originalPayloadJson,
          original_payload_sha256 AS originalPayloadSha256, template_metadata_json AS templateMetadataJson,
          lines_json AS linesJson, visible_columns_json AS visibleColumnsJson,
          subject_version_code AS subjectVersionCode, original_published_at_iso AS originalPublishedAtIso,
          reason, operator_name AS operatorName, change_summary AS changeSummary, content_sha256 AS contentSha256
        FROM `${route.enterpriseReportTemplateVersionTable}`
        WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        ORDER BY BINARY version_code
        """)
    List<ReportTemplateVersionRow> selectRawVersions(@Param("route") TenantTableRouteService.Route route,
        @Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT template_code AS templateCode, version_code AS versionCode,
          configuration_state AS configurationState, version_origin AS versionOrigin,
          missing_fields_json AS missingFieldsJson, original_payload_json AS originalPayloadJson,
          original_payload_sha256 AS originalPayloadSha256, template_metadata_json AS templateMetadataJson,
          lines_json AS linesJson, visible_columns_json AS visibleColumnsJson,
          subject_version_code AS subjectVersionCode, original_published_at_iso AS originalPublishedAtIso,
          reason, operator_name AS operatorName, change_summary AS changeSummary, content_sha256 AS contentSha256
        FROM `${scope.reportTemplateVersionTable}`
        WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
        ORDER BY BINARY version_code
        """)
    List<ReportTemplateVersionRow> selectRawVersionsForReportRead(
        @Param("scope") TenantTableRouteService.ReportReadScope scope,
        @Param("templateCode") String templateCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT template_code AS templateCode, version_code AS versionCode,
          configuration_state AS configurationState, version_origin AS versionOrigin,
          missing_fields_json AS missingFieldsJson, original_payload_json AS originalPayloadJson,
          original_payload_sha256 AS originalPayloadSha256, template_metadata_json AS templateMetadataJson,
          lines_json AS linesJson, visible_columns_json AS visibleColumnsJson,
          subject_version_code AS subjectVersionCode, original_published_at_iso AS originalPublishedAtIso,
          reason, operator_name AS operatorName, change_summary AS changeSummary, content_sha256 AS contentSha256
        FROM `${route.enterpriseReportTemplateVersionTable}`
        WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
          AND version_code=#{versionCode} AND BINARY version_code=BINARY #{versionCode}
        """)
    ReportTemplateVersionRow selectRawVersion(@Param("route") TenantTableRouteService.Route route,
        @Param("templateCode") String templateCode, @Param("versionCode") String versionCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT template_code AS templateCode, version_code AS versionCode,
          configuration_state AS configurationState, version_origin AS versionOrigin,
          missing_fields_json AS missingFieldsJson, original_payload_json AS originalPayloadJson,
          original_payload_sha256 AS originalPayloadSha256, template_metadata_json AS templateMetadataJson,
          lines_json AS linesJson, visible_columns_json AS visibleColumnsJson,
          subject_version_code AS subjectVersionCode, original_published_at_iso AS originalPublishedAtIso,
          reason, operator_name AS operatorName, change_summary AS changeSummary, content_sha256 AS contentSha256
        FROM `${scope.reportTemplateVersionTable}`
        WHERE template_code=#{templateCode} AND BINARY template_code=BINARY #{templateCode}
          AND version_code=#{versionCode} AND BINARY version_code=BINARY #{versionCode}
        """)
    ReportTemplateVersionRow selectRawVersionForReportRead(
        @Param("scope") TenantTableRouteService.ReportReadScope scope,
        @Param("templateCode") String templateCode, @Param("versionCode") String versionCode);

    default List<ReportTemplateVersionRow> findVersions(TenantTableRouteService.Route route, String templateCode) {
        requireRoute(route);
        requireTemplateCode(templateCode);
        List<ReportTemplateVersionRow> rows = selectRawVersions(route, templateCode);
        if (rows == null) throw invalidIdentity();
        return rows.stream().map(row -> checked(row, templateCode, null)).toList();
    }

    default List<ReportTemplateVersionRow> findVersionsForReportRead(
        TenantTableRouteService.ReportReadScope scope, String templateCode) {
        requireTemplateCode(templateCode);
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        TenantTableRouteService.ReportReadScope.requireForSql(scope);
        List<ReportTemplateVersionRow> rows = selectRawVersionsForReportRead(scope, templateCode);
        scope.afterSql();
        if (rows == null) throw invalidIdentity();
        return rows.stream().map(row -> checked(row, templateCode, null)).toList();
    }

    default List<ReportTemplateVersionRow> findVersionsForWrite(
        TenantTableRouteService.ReportWriteScope scope, String templateCode) {
        return findScopedVersions(scope, templateCode, null);
    }

    default ReportTemplateVersionRow readCompleteVersionForWrite(TenantTableRouteService.ReportWriteScope scope,
        String templateCode, String versionCode) {
        requireVersionCode(versionCode);
        var rows = findScopedVersions(scope, templateCode, versionCode);
        if (rows.size() != 1 || !"COMPLETE".equals(rows.getFirst().configurationState())) throw invalidIdentity();
        return rows.getFirst();
    }

    default Optional<ReportTemplateVersionRow> findFirstVersionForCopy(TenantTableRouteService.ReportWriteScope scope,
        String templateCode) {
        requireTemplateCode(templateCode);
        scope.beforeSql();
        List<ReportTemplateVersionRow> rows;
        try { rows = selectRawVersionsForWrite(scope, templateCode, "v1"); }
        finally { scope.afterSql(); }
        if (rows == null || rows.size() != 1) return Optional.empty();
        try { return Optional.of(checked(rows.getFirst(), templateCode, "v1")); }
        catch (IllegalArgumentException invalidVersion) { return Optional.empty(); }
    }

    private List<ReportTemplateVersionRow> findScopedVersions(
        TenantTableRouteService.ReportWriteScope scope, String templateCode, String versionCode) {
        requireTemplateCode(templateCode);
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        List<ReportTemplateVersionRow> rows;
        try { rows = selectRawVersionsForWrite(scope, templateCode, versionCode); }
        finally { scope.afterSql(); }
        if (rows == null) throw invalidIdentity();
        return rows.stream().map(row -> checked(row, templateCode, versionCode)).toList();
    }

    default List<ReportTemplateVersionRow> findVersionsForInitialization(
        TenantTableRouteService.ReportInitializationScope scope, String templateCode) {
        requireTemplateCode(templateCode);
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        List<ReportTemplateVersionRow> rows;
        try { rows = selectRawVersionsForInitialization(scope, templateCode); }
        finally { scope.afterSql(); }
        if (rows == null) throw invalidIdentity();
        java.util.Set<String> versionCodes = new java.util.HashSet<>();
        return rows.stream().map(row -> {
            ReportTemplateVersionRow valid = checked(row, templateCode, null);
            if (!versionCodes.add(valid.versionCode())) throw invalidIdentity();
            return valid;
        }).toList();
    }

    default int appendForWrite(TenantTableRouteService.ReportWriteScope scope, ReportTemplateVersionRow row) {
        if (scope == null || row == null) throw invalidIdentity();
        ReportTemplateVersionIntegrity.requireComplete(ReportTemplateVersionIntegrity.Scope.ENTERPRISE, row);
        scope.beforeSql();
        try { return insertRawVersionForWrite(scope, row); }
        finally { scope.afterSql(); }
    }

    default int appendForInitialization(TenantTableRouteService.ReportInitializationScope scope,
        ReportTemplateVersionRow row) {
        if (scope == null || row == null || !scope.getTargetTemplateCode().equals(row.templateCode())) {
            throw invalidIdentity();
        }
        ReportTemplateVersionIntegrity.requireComplete(ReportTemplateVersionIntegrity.Scope.ENTERPRISE, row);
        scope.beforeSql();
        try { return insertRawVersionForInitialization(scope, row); }
        finally { scope.afterSql(); }
    }

    default int deleteVersionsForWrite(TenantTableRouteService.ReportWriteScope scope, String templateCode) {
        requireTemplateCode(templateCode);
        if (scope == null) throw invalidIdentity();
        scope.beforeSql();
        try { return deleteRawVersionsForWrite(scope, templateCode); }
        finally { scope.afterSql(); }
    }

    default Optional<ReportTemplateVersionRow> findVersion(TenantTableRouteService.Route route,
        String templateCode, String versionCode) {
        requireRoute(route);
        requireTemplateCode(templateCode);
        requireVersionCode(versionCode);
        ReportTemplateVersionRow row = selectRawVersion(route, templateCode, versionCode);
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

    private static void requireRoute(TenantTableRouteService.Route route) {
        if (route == null) throw invalidIdentity();
        route.getEnterpriseReportTemplateVersionTable();
    }

    private static ReportTemplateVersionRow checked(ReportTemplateVersionRow row,
        String templateCode, String versionCode) {
        ReportTemplateVersionIntegrity.validate(ReportTemplateVersionIntegrity.Scope.ENTERPRISE, row);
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
        return new IllegalArgumentException("企业报表模板版本读取不符合身份或完整性约束");
    }
}
