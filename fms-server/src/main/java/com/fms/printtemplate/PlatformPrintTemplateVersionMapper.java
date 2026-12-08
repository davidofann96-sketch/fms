package com.fms.printtemplate;

import com.fms.auth.PlatformIdentityAuthorizationReader.PlatformManagementActor;
import java.math.BigInteger;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
interface PlatformPrintTemplateVersionMapper {
    String HISTORY = PrintTemplateVersionMapper.COLUMNS + PrintTemplateVersionMapper.PLATFORM;

    @Select("SELECT COUNT(*)" + PrintTemplateVersionMapper.PLATFORM)
    long count(@Param("templateId") long templateId);

    @Select(PrintTemplateVersionMapper.SUMMARY_COLUMNS + PrintTemplateVersionMapper.PLATFORM
        + " ORDER BY version_no DESC LIMIT #{size} OFFSET #{offset}")
    List<PrintTemplateVersionRow.Summary> page(@Param("templateId") long templateId, @Param("size") int size,
        @Param("offset") long offset);

    @Select(HISTORY + " ORDER BY version_no DESC LIMIT 1")
    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    PrintTemplateVersionRow newest(@Param("templateId") long templateId);

    @Insert("""
        INSERT INTO platform_system_print_template_version
            (template_id, version_no, schema_version, components_json, layout_json, semantic_sha256,
             field_catalog_sha256, image_refs_sha256, font_refs_sha256, created_by_user_id, created_at_utc)
        VALUES (#{id}, #{number}, #{content.schemaVersion}, #{content.componentsJson}, #{content.layoutJson},
                #{content.semanticSha256}, #{content.fieldCatalogSha256}, #{content.imageRefsSha256},
                #{content.fontRefsSha256}, #{actor}, UTC_TIMESTAMP(6))
        """)
    int append(@Param("id") long id, @Param("number") long number, @Param("content") PrintTemplateVersionRow content,
        @Param("actor") long actor);

    @Update("""
        UPDATE platform_system_print_template SET template_name=#{name}, components_json=#{components},
            current_version_id=#{version}, revision=revision+1
        WHERE id=#{id} AND revision=#{revision} AND current_version_id <=> #{previous}
        """)
    int update(@Param("id") long id, @Param("revision") long revision, @Param("previous") Long previous,
        @Param("name") String name, @Param("components") String components, @Param("version") long version);

    @Update("""
        UPDATE platform_system_print_template
           SET template_name=#{name}, components_json=#{components}, layout_json=#{layout},
               current_version_id=#{version}, revision=revision+1
         WHERE id=#{id} AND revision=#{revision} AND current_version_id <=> #{previous}
        """)
    int saveLayout(@Param("id") long id, @Param("revision") long revision, @Param("previous") Long previous,
        @Param("name") String name, @Param("components") String components, @Param("layout") String layout,
        @Param("version") long version);

    @Insert("""
        INSERT INTO platform_system_print_template
            (template_code, template_name, voucher_type, source, is_default, enabled, source_template_code,
             components_json, layout_json, revision)
        VALUES (#{code}, #{name}, #{type}, '系统预置', 0, 1, NULL, #{components}, #{layout}, 1)
        """)
    int insertPreset(@Param("code") byte[] code, @Param("name") String name, @Param("type") byte[] type,
        @Param("components") String components, @Param("layout") String layout);

    @Update("""
        UPDATE platform_system_print_template SET current_version_id=#{version}
        WHERE id=#{id} AND current_version_id IS NULL AND revision=1
        """)
    int pointFirst(@Param("id") long id, @Param("version") long version);

    @Select("SELECT guard_id FROM platform_audit_identity_guard ORDER BY guard_id FOR UPDATE")
    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    List<Integer> lockAuditGuard();

    @Select("SELECT UUID_SHORT()")
    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    BigInteger nextAuditId();

    @Insert("""
        INSERT INTO platform_business_audit_event
            (event_id,event_schema_version,actor_kind,operator_user_id,operator_username,operator_real_name,client_ip,
             module_code,action_type,target_type,target_code,result_code,change_summary,before_state,after_state,occurred_at_iso)
        VALUES (#{eventId},1,'PLATFORM_USER',#{actor.userId},#{username},#{actor.realName},#{actor.clientIp},
            '16',#{action},'打印模板',#{target},'SUCCESS',#{action},
            CAST(#{before} AS JSON),CAST(#{after} AS JSON),#{time})
        """)
    int audit(@Param("eventId") long eventId, @Param("action") String action, @Param("actor") PlatformManagementActor actor,
        @Param("username") byte[] username, @Param("target") byte[] target, @Param("before") String before,
        @Param("after") String after, @Param("time") String time);
}
