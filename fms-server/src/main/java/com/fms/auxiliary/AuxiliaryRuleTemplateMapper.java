package com.fms.auxiliary;

import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 固定访问05规则模板、04确切科目来源和本次成功审计。 */
@Mapper
interface AuxiliaryRuleTemplateMapper {
    String SELECT_TEMPLATE = """
        SELECT v.template_id, v.template_code, v.version_code, COALESCE(m.revision,v.revision) AS revision,
               COALESCE(m.enabled,v.enabled) AS enabled, v.defaults_json, v.version_no,
               v.revision AS version_revision, m.version_no IS NOT NULL AS anchored
        FROM system_auxiliary_type_preset_version v
        LEFT JOIN system_auxiliary_type_preset_version m
          ON m.record_type = v.record_type AND m.template_id = v.template_id AND m.version_no = 0
        WHERE v.record_type = 'AUX_RULE_TEMPLATE' AND v.version_no > 0
        """;
    String CURRENT = """
        AND CAST(v.version_no AS CHAR) = CASE WHEN m.template_id IS NULL THEN '1'
          ELSE JSON_UNQUOTE(JSON_EXTRACT(m.defaults_json, '$.currentVersionNo')) END
        AND (m.template_id IS NULL OR m.template_code = v.template_code)
        """;

    record Row(Long id, byte[] code, String version, Long revision, Integer enabled, String definition,
               Long versionNo, Long versionRevision, Boolean anchored) {}

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "templateRow")
    @ConstructorArgs({@Arg(column = "template_id", javaType = Long.class),
        @Arg(column = "template_code", javaType = byte[].class), @Arg(column = "version_code", javaType = String.class),
        @Arg(column = "revision", javaType = Long.class), @Arg(column = "enabled", javaType = Integer.class),
        @Arg(column = "defaults_json", javaType = String.class),
        @Arg(column = "version_no", javaType = Long.class),
        @Arg(column = "version_revision", javaType = Long.class),
        @Arg(column = "anchored", javaType = Boolean.class)})
    @Select(SELECT_TEMPLATE + CURRENT + " ORDER BY v.template_id")
    List<Row> list();

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("templateRow")
    @Select(SELECT_TEMPLATE + CURRENT + " AND COALESCE(m.enabled,v.enabled) = 1 ORDER BY v.template_id")
    List<Row> listEnabled();

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("templateRow")
    @Select(SELECT_TEMPLATE + CURRENT + " AND v.template_id = #{id}")
    Row current(@Param("id") long id);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("templateRow")
    @Select(SELECT_TEMPLATE + " AND v.template_id = #{id} AND v.version_no = #{versionNo}"
        + " AND ((m.template_id IS NULL AND v.version_no = 1) OR m.template_code = v.template_code)")
    Row version(@Param("id") long id, @Param("versionNo") long versionNo);

    // 维护和采用先锁同一身份。老记录的首版也锁住，首次追加版本时可安全建立主档。
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT version_no FROM system_auxiliary_type_preset_version
        WHERE record_type = 'AUX_RULE_TEMPLATE' AND template_id = #{id} AND version_no IN (0,1)
        ORDER BY version_no FOR UPDATE
        """)
    List<Long> lockIdentity(@Param("id") long id);

    @Insert("""
        INSERT INTO system_auxiliary_type_preset_version
            (record_type, template_id, template_code, version_no, version_code, revision, enabled, defaults_json, created_at_utc)
        VALUES ('AUX_RULE_TEMPLATE', #{row.id}, #{row.code}, #{row.versionNo}, #{row.version}, #{row.versionRevision},
                1, CAST(#{row.definition} AS JSON), UTC_TIMESTAMP(6))
        """)
    int append(@Param("row") Row row);

    @Insert("""
        INSERT INTO system_auxiliary_type_preset_version
            (record_type, template_id, template_code, version_no, version_code, revision, enabled, defaults_json, created_at_utc)
        VALUES ('AUX_RULE_TEMPLATE', #{row.id}, #{row.code}, 0, NULL, #{row.revision}, #{row.enabled},
                JSON_OBJECT('currentVersionNo', CAST(#{row.versionNo} AS CHAR)), UTC_TIMESTAMP(6))
        """)
    int insertMain(@Param("row") Row row);

    @Update("""
        UPDATE system_auxiliary_type_preset_version
        SET revision = #{row.revision}, enabled = #{row.enabled},
            defaults_json = JSON_OBJECT('currentVersionNo', CAST(#{row.versionNo} AS CHAR))
        WHERE record_type = 'AUX_RULE_TEMPLATE' AND template_id = #{row.id}
          AND version_no = 0 AND revision = #{previous}
        """)
    int updateMain(@Param("row") Row row, @Param("previous") long previous);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        SELECT status FROM platform_system_subject_version
        WHERE year = #{year} AND version_code = #{version} AND BINARY version_code = BINARY #{version}
        <if test="lock">FOR SHARE</if>
        </script>
        """)
    String findSourceStatus(@Param("year") int year, @Param("version") String version, @Param("lock") boolean lock);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        SELECT subject_code FROM system_accounting_subject_template
        WHERE year = #{year} AND version_code = #{version} AND BINARY version_code = BINARY #{version}
        <choose>
          <when test="category">AND category = #{ref} AND BINARY category = BINARY #{ref}</when>
          <otherwise>AND subject_code = #{ref} AND BINARY subject_code = BINARY #{ref}</otherwise>
        </choose>
        ORDER BY subject_code LIMIT 1
        <if test="lock">FOR SHARE</if>
        </script>
        """)
    String findSourceScope(@Param("year") int year, @Param("version") String version,
        @Param("category") boolean category, @Param("ref") String ref, @Param("lock") boolean lock);

    record Audit(long id, long actorId, byte[] username, String realName, String clientIp, String action,
                 byte[] targetCode, String beforeState, String afterState, byte[] namespace, byte[] eventKey, byte[] hash) {}

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT EXISTS (
          SELECT 1 FROM platform_business_audit_event
          WHERE source_identity_hash = #{row.hash} AND source_namespace = #{row.namespace}
            AND source_event_key = #{row.eventKey} AND source_subevent_present = 0 AND source_subevent_key IS NULL
          UNION ALL
          SELECT 1 FROM platform_audit_archive_index
          WHERE source_domain = 'PLATFORM' AND owner_id = 1 AND source_identity_hash = #{row.hash}
            AND source_namespace = #{row.namespace} AND source_event_key = #{row.eventKey}
            AND source_subevent_present = 0 AND source_subevent_key IS NULL
        )
        """)
    boolean auditExists(@Param("row") Audit row);

    @Insert("""
        INSERT INTO platform_business_audit_event
          (event_id, event_schema_version, actor_kind, operator_user_id, operator_username, operator_real_name, client_ip,
           module_code, action_type, target_type, target_code, result_code, change_summary,
           before_state, after_state, occurred_at_iso, source_namespace, source_event_key,
           source_subevent_present, source_subevent_key, source_identity_hash)
        VALUES (#{row.id}, 1, 'PLATFORM_USER', #{row.actorId}, #{row.username}, #{row.realName,jdbcType=LONGVARCHAR},
          #{row.clientIp}, '05', #{row.action}, '辅助规则模板', #{row.targetCode}, 'SUCCESS', #{row.action},
          CAST(#{row.beforeState,jdbcType=LONGVARCHAR} AS JSON), CAST(#{row.afterState} AS JSON),
          DATE_FORMAT(UTC_TIMESTAMP(), '%Y-%m-%dT%H:%i:%sZ'), #{row.namespace}, #{row.eventKey}, 0, NULL, #{row.hash})
        """)
    int appendAudit(@Param("row") Audit row);
}
