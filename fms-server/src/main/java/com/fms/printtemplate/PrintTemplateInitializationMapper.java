package com.fms.printtemplate;

import com.fms.tenant.TenantTableRouteService.PrintInitializationScope;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
interface PrintTemplateInitializationMapper {
    @Select("SELECT id FROM `${scope.enterprisePrintTemplateTable}` ORDER BY id FOR UPDATE")
    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    List<Long> lockTargets(@Param("scope") PrintInitializationScope scope);

    @Insert("""
        INSERT INTO `${scope.enterprisePrintTemplateTable}`
            (template_code,template_name,voucher_type,source,is_default,enabled,source_template_code,
             components_json,layout_json,revision,source_domain,source_template_id,source_version_id)
        VALUES (#{code},#{name},#{source.voucherTypeBytes},'企业自定义',#{defaultFlag},1,#{source.templateCodeBytes},
             #{content.componentsJson},#{content.layoutJson},1,'PLATFORM',#{source.id},#{content.versionId})
        """)
    int insertMaster(@Param("scope") PrintInitializationScope scope,@Param("code") byte[] code,
        @Param("name") String name,@Param("source") PrintTemplatePersistenceRow source,
        @Param("content") PrintTemplateVersionRow version,@Param("defaultFlag") int defaultFlag);

    @Insert("""
        INSERT INTO `${scope.enterprisePrintTemplateVersionTable}`
            (template_id,version_no,schema_version,components_json,layout_json,semantic_sha256,
             field_catalog_sha256,image_refs_sha256,font_refs_sha256,created_by_user_id,created_at_utc)
        VALUES (#{id},1,#{content.schemaVersion},#{content.componentsJson},#{content.layoutJson},
            #{content.semanticSha256},#{content.fieldCatalogSha256},#{content.imageRefsSha256},
            #{content.fontRefsSha256},#{actor},UTC_TIMESTAMP(6))
        """)
    int insertVersion(@Param("scope") PrintInitializationScope scope,@Param("id") long id,
        @Param("content") PrintTemplateVersionRow content,@Param("actor") long actor);

    @Select(PrintTemplateVersionMapper.COLUMNS + PrintTemplateVersionMapper.ENTERPRISE + " AND version_no=1")
    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    PrintTemplateVersionRow firstVersion(@Param("scope") PrintInitializationScope scope,@Param("templateId") long id);

    @Update("""
        UPDATE `${scope.enterprisePrintTemplateTable}` SET current_version_id=#{version}
        WHERE id=#{id} AND current_version_id IS NULL AND revision=1
        """)
    int pointFirst(@Param("scope") PrintInitializationScope scope,@Param("id") long id,@Param("version") long version);
}
