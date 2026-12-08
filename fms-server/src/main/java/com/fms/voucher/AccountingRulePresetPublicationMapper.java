package com.fms.voucher;

import java.math.BigInteger;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 07 预置主档、版本和收据均按发布服务选定的记录类型隔离。 */
@Mapper
interface AccountingRulePresetPublicationMapper {
    record Main(Long id, Long revision, Integer enabled, String pointer) {}
    record Version(Long versionNo, Long revision, String versionCode, String content) {}
    record Audit(long eventId, long actorId, byte[] username, String realName, String clientIp, String action,
                 String targetType, byte[] code, String before, String after) {}

    String VERSION = """
        SELECT version_no AS versionNo, revision, version_code AS versionCode, defaults_json AS content
        FROM system_auxiliary_type_preset_version
        WHERE record_type = #{recordType} AND template_id = #{id} AND template_code = #{code}
        """;

    String MAIN = """
        SELECT template_id AS id, revision, enabled + 0 AS enabled, defaults_json AS pointer
        FROM system_auxiliary_type_preset_version
        WHERE record_type = #{recordType} AND template_code = #{code} AND version_no = 0
        """;

    @Select(MAIN)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Main read(@Param("recordType") String recordType, @Param("code") byte[] code);

    @Select(MAIN + " FOR UPDATE")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Main lock(@Param("recordType") String recordType, @Param("code") byte[] code);

    @Insert("""
        INSERT INTO system_auxiliary_type_preset_version
            (record_type,template_id,template_code,version_no,version_code,revision,enabled,defaults_json,created_at_utc)
        VALUES (#{recordType},#{id},#{code},0,NULL,1,1,JSON_OBJECT('currentVersionNo','1'),UTC_TIMESTAMP(6))
        ON DUPLICATE KEY UPDATE template_id = template_id
        """)
    void createOrLock(@Param("recordType") String recordType, @Param("id") long id, @Param("code") byte[] code);

    @Select(VERSION + " AND version_no = #{version}")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Version version(@Param("recordType") String recordType, @Param("id") long id, @Param("code") byte[] code,
                    @Param("version") long version);

    @Select(VERSION + """
         AND version_no > 0
         AND BINARY JSON_UNQUOTE(JSON_EXTRACT(defaults_json, '$.publication.actorId')) = BINARY #{actorId}
         AND BINARY JSON_UNQUOTE(JSON_EXTRACT(defaults_json, '$.publication.requestKey')) = BINARY #{requestKey}
         LIMIT 2
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<Version> published(@Param("recordType") String recordType, @Param("id") long id, @Param("code") byte[] code,
                            @Param("actorId") String actorId, @Param("requestKey") String requestKey);

    @Insert("""
        INSERT INTO system_auxiliary_type_preset_version
            (record_type,template_id,template_code,version_no,version_code,revision,enabled,defaults_json,created_at_utc)
        VALUES (#{recordType},#{id},#{code},#{version},#{versionCode},#{revision},NULL,
                CAST(#{content} AS JSON),UTC_TIMESTAMP(6))
        """)
    int append(@Param("recordType") String recordType, @Param("id") long id, @Param("code") byte[] code,
               @Param("version") long version,
               @Param("versionCode") String versionCode, @Param("revision") long revision, @Param("content") String content);

    @Update("""
        UPDATE system_auxiliary_type_preset_version
        SET revision = #{nextRevision}, defaults_json = JSON_OBJECT('currentVersionNo',#{version})
        WHERE record_type = #{recordType} AND template_id = #{id} AND template_code = #{code}
          AND version_no = 0 AND revision = #{expected}
        """)
    int pointTo(@Param("recordType") String recordType, @Param("id") long id, @Param("code") byte[] code,
                @Param("expected") long expected,
                @Param("nextRevision") long nextRevision, @Param("version") String version);

    @Update("""
        UPDATE system_auxiliary_type_preset_version
        SET revision = #{nextRevision}, enabled = #{enabled}
        WHERE record_type = #{recordType} AND template_id = #{id} AND template_code = #{code}
          AND version_no = 0 AND revision = #{expected}
        """)
    int setEnabled(@Param("recordType") String recordType, @Param("id") long id, @Param("code") byte[] code,
                   @Param("expected") long expected,
                   @Param("nextRevision") long nextRevision, @Param("enabled") boolean enabled);

    @Select("SELECT UUID_SHORT()")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    BigInteger allocateId();

    @Select("SELECT guard_id FROM platform_audit_identity_guard ORDER BY guard_id FOR UPDATE")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<Integer> lockAuditGuard();

    @Insert("""
        INSERT INTO platform_business_audit_event
            (event_id,event_schema_version,actor_kind,operator_user_id,operator_username,operator_real_name,client_ip,
             module_code,action_type,target_type,target_code,result_code,change_summary,before_state,after_state,occurred_at_iso)
        VALUES (#{eventId},1,'PLATFORM_USER',#{actorId},#{username},#{realName,jdbcType=LONGVARCHAR},#{clientIp},
                '07',#{action},#{targetType},#{code},'SUCCESS',#{action},
                CAST(#{before} AS JSON),CAST(#{after} AS JSON),DATE_FORMAT(UTC_TIMESTAMP(),'%Y-%m-%dT%H:%i:%sZ'))
        """)
    int audit(Audit event);
}
