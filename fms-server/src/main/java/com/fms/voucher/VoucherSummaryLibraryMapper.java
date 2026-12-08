package com.fms.voucher;

import java.math.BigInteger;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 平台摘要库主档、不可变版本和同连接审计。 */
@Mapper
interface VoucherSummaryLibraryMapper {
    String TYPE = "VOUCHER_SUMMARY_PRESET";
    String TABLE = "system_auxiliary_type_preset_version";
    String TYPE_FILTER = "record_type = '" + TYPE + "'";
    String MAIN = "SELECT template_id AS id, template_code AS code, revision, enabled + 0 AS enabled, "
        + "defaults_json AS pointer FROM " + TABLE + " WHERE " + TYPE_FILTER + " AND version_no = 0";
    String VERSION_COLUMNS = "version_no AS versionNo, revision, version_code AS versionCode, defaults_json AS content";
    String VERSIONS = "SELECT " + VERSION_COLUMNS + " FROM " + TABLE + " WHERE " + TYPE_FILTER
        + " AND template_id = #{id} AND template_code = #{code}";

    record Main(Long id, byte[] code, Long revision, Integer enabled, String pointer) {}
    record Version(Long versionNo, Long revision, String versionCode, String content) {}
    record Selection(Long id, byte[] code, Long revision, String pointer, Long versionNo, Long versionRevision,
                     String versionCode, String content) {}

    @Select(MAIN + " AND template_code = #{code} FOR SHARE")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Main readByCode(@Param("code") byte[] code);

    @Select(MAIN + " AND template_code = #{code} FOR UPDATE")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Main lockByCode(@Param("code") byte[] code);

    @Select(MAIN + " AND template_id = #{id} FOR SHARE")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Main lockForAdoption(@Param("id") long id);

    @Select(VERSIONS + " AND version_no = #{version} FOR SHARE")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Version version(@Param("id") long id, @Param("code") byte[] code, @Param("version") long version);

    @Select(VERSIONS + """
         AND version_no > 0
         AND BINARY JSON_UNQUOTE(JSON_EXTRACT(defaults_json, '$.publication.actorId')) = BINARY #{actor}
         AND BINARY JSON_UNQUOTE(JSON_EXTRACT(defaults_json, '$.publication.requestKey')) = BINARY #{key}
         LIMIT 2
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<Version> published(@Param("id") long id, @Param("code") byte[] code,
                            @Param("actor") String actor, @Param("key") String key);

    @Select("""
        SELECT m.template_id AS id, m.template_code AS code, m.revision, m.defaults_json AS pointer,
               v.version_no AS versionNo, v.revision AS versionRevision, v.version_code AS versionCode,
               v.defaults_json AS content
        FROM system_auxiliary_type_preset_version m
        LEFT JOIN system_auxiliary_type_preset_version v
          ON v.record_type = m.record_type AND v.template_id = m.template_id AND v.template_code = m.template_code
          AND v.version_no > 0
          AND v.version_no = CAST(JSON_UNQUOTE(JSON_EXTRACT(m.defaults_json, '$.currentVersionNo')) AS UNSIGNED)
        WHERE m.record_type = 'VOUCHER_SUMMARY_PRESET' AND m.version_no = 0 AND m.enabled = 1
        ORDER BY m.template_code
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<Selection> selectable();

    @Select("SELECT UUID_SHORT()")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    BigInteger allocateId();

    @Insert("""
        INSERT INTO system_auxiliary_type_preset_version
            (record_type,template_id,template_code,version_no,version_code,revision,enabled,defaults_json,created_at_utc)
        VALUES ('VOUCHER_SUMMARY_PRESET',#{id},#{code},0,NULL,1,1,JSON_OBJECT('currentVersionNo','1'),UTC_TIMESTAMP(6))
        ON DUPLICATE KEY UPDATE template_id = template_id
        """)
    void createOrLockMain(@Param("id") long id, @Param("code") byte[] code);

    @Insert("""
        INSERT INTO system_auxiliary_type_preset_version
            (record_type,template_id,template_code,version_no,version_code,revision,enabled,defaults_json,created_at_utc)
        VALUES ('VOUCHER_SUMMARY_PRESET',#{id},#{code},#{version},#{versionCode},#{revision},NULL,
                CAST(#{content} AS JSON),UTC_TIMESTAMP(6))
        """)
    int append(@Param("id") long id, @Param("code") byte[] code, @Param("version") long version,
               @Param("versionCode") String versionCode, @Param("revision") long revision, @Param("content") String content);

    @Update("""
        UPDATE system_auxiliary_type_preset_version
        SET revision = #{nextRevision}, defaults_json = JSON_OBJECT('currentVersionNo',#{version})
        WHERE record_type = 'VOUCHER_SUMMARY_PRESET' AND template_id = #{id} AND version_no = 0 AND revision = #{expected}
        """)
    int pointToVersion(@Param("id") long id, @Param("expected") long expected, @Param("nextRevision") long nextRevision,
                       @Param("version") String version);

    @Update("""
        UPDATE system_auxiliary_type_preset_version
        SET revision = #{nextRevision}, enabled = #{enabled}
        WHERE record_type = 'VOUCHER_SUMMARY_PRESET' AND template_id = #{id} AND version_no = 0 AND revision = #{expected}
        """)
    int setEnabled(@Param("id") long id, @Param("expected") long expected, @Param("nextRevision") long nextRevision,
                   @Param("enabled") boolean enabled);

    @Select("SELECT guard_id FROM platform_audit_identity_guard ORDER BY guard_id FOR UPDATE")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<Integer> lockAuditGuard();

    record Audit(long eventId, long actorId, byte[] username, String name, String clientIp, String action,
                 byte[] targetCode, String before, String after) {}

    @Insert("""
        INSERT INTO platform_business_audit_event
            (event_id,event_schema_version,actor_kind,operator_user_id,operator_username,operator_real_name,client_ip,
             module_code,action_type,target_type,target_code,result_code,change_summary,before_state,after_state,occurred_at_iso)
        VALUES (#{eventId},1,'PLATFORM_USER',#{actorId},#{username},#{name,jdbcType=LONGVARCHAR},#{clientIp},
                '07',#{action},'平台摘要库',#{targetCode},'SUCCESS',#{action},
                CAST(#{before} AS JSON),CAST(#{after} AS JSON),DATE_FORMAT(UTC_TIMESTAMP(),'%Y-%m-%dT%H:%i:%sZ'))
        """)
    int audit(Audit event);
}
