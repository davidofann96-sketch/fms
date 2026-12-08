package com.fms.printtemplate;

import com.fms.tenant.TenantTableRouteService.PrintManageScope;
import com.fms.tenant.TenantTableRouteService.PrintViewScope;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
interface PrintTemplateVersionMapper {
    String SUMMARY_COLUMNS = """
        SELECT CAST(template_id AS CHAR) AS templateId, CAST(id AS CHAR) AS versionId,
               CAST(version_no AS CHAR) AS versionNo, schema_version AS schemaVersion,
               DATE_FORMAT(created_at_utc, '%Y-%m-%dT%H:%i:%s.%fZ') AS createdAt,
               DATE_FORMAT(archived_at_utc, '%Y-%m-%dT%H:%i:%s.%fZ') AS archivedAt
        """;
    String FIELDS = """
        SELECT template_id AS templateId, id AS versionId, version_no AS versionNo, schema_version AS schemaVersion,
               components_json AS componentsJson, layout_json AS layoutJson, semantic_sha256 AS semanticSha256,
               field_catalog_sha256 AS fieldCatalogSha256, image_refs_sha256 AS imageRefsSha256,
               font_refs_sha256 AS fontRefsSha256,
               DATE_FORMAT(created_at_utc, '%Y-%m-%dT%H:%i:%s.%fZ') AS createdAt,
               DATE_FORMAT(archived_at_utc, '%Y-%m-%dT%H:%i:%s.%fZ') AS archivedAt
        """;
    String COLUMNS = FIELDS + ", NULL AS sourceCodeBytes ";
    String ENTERPRISE = " FROM `${scope.enterprisePrintTemplateVersionTable}` WHERE template_id=#{templateId}";
    String PLATFORM = " FROM `platform_system_print_template_version` WHERE template_id=#{templateId}";

    @Select("SELECT COUNT(*)" + ENTERPRISE)
    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    long count(@Param("scope") PrintViewScope scope, @Param("templateId") long templateId);

    @Select(SUMMARY_COLUMNS + ENTERPRISE + " ORDER BY version_no DESC LIMIT #{limit} OFFSET #{offset}")
    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    List<PrintTemplateVersionRow.Summary> page(@Param("scope") PrintViewScope scope, @Param("templateId") long templateId,
        @Param("limit") int limit, @Param("offset") long offset);

    @Select(COLUMNS + ENTERPRISE + " AND id=#{versionId}")
    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    PrintTemplateVersionRow byId(@Param("scope") Object scope, @Param("templateId") long templateId,
        @Param("versionId") long versionId);

    @Select(FIELDS + ", (SELECT t.template_code FROM platform_system_print_template t WHERE t.id=#{templateId}) AS sourceCodeBytes "
        + PLATFORM + " AND id=#{versionId}")
    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    PrintTemplateVersionRow platformVersion(@Param("templateId") long templateId, @Param("versionId") long versionId);

    @Select(COLUMNS + ENTERPRISE + " ORDER BY version_no DESC LIMIT 1")
    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    PrintTemplateVersionRow newest(@Param("scope") PrintManageScope scope, @Param("templateId") long templateId);

    @Insert("""
        INSERT INTO `${scope.enterprisePrintTemplateVersionWriteTable}`
            (template_id, version_no, schema_version, components_json, layout_json, semantic_sha256,
             field_catalog_sha256, image_refs_sha256, font_refs_sha256, created_by_user_id, created_at_utc)
        VALUES (#{templateId}, #{number}, #{content.schemaVersion}, #{content.componentsJson}, #{content.layoutJson},
                #{content.semanticSha256}, #{content.fieldCatalogSha256}, #{content.imageRefsSha256},
                #{content.fontRefsSha256}, #{actorId}, UTC_TIMESTAMP(6))
        """)
    int append(@Param("scope") PrintManageScope scope, @Param("templateId") long templateId,
        @Param("number") long number, @Param("content") PrintTemplateVersionRow content,
        @Param("actorId") long actorId);

    @Update("""
        UPDATE `${scope.enterprisePrintTemplateWriteTable}`
           SET current_version_id=#{versionId}, revision=revision+#{increment}
         WHERE id=#{templateId} AND revision=#{revision} AND current_version_id <=> #{previousVersionId}
        """)
    int point(@Param("scope") PrintManageScope scope, @Param("templateId") long templateId,
        @Param("revision") long revision, @Param("previousVersionId") Long previousVersionId,
        @Param("versionId") long versionId, @Param("increment") int increment);

    @Select("SELECT COUNT(*) FROM `${scope.enterprisePrintTemplateTable}` WHERE source_domain='ENTERPRISE' AND source_template_id=#{id}")
    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    long enterpriseCopies(@Param("scope") PrintManageScope scope, @Param("id") long id);
}
