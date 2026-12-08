package com.fms.auxiliary;

import java.math.BigInteger;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 05 平台预置版本及该次变更的平台业务审计，仅使用固定公共表。 */
@Mapper
interface AuxiliaryPresetVersionMapper {
    String DEFAULT_RECORD = "record_type = 'AUX_TYPE_DEFAULT' AND template_id = 0 AND template_code = 'AUXILIARY_TYPES'";

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT defaults_json FROM system_auxiliary_type_preset_version WHERE " + DEFAULT_RECORD + " AND version_no = 1 FOR UPDATE")
    String lockBaseline();

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT MAX(version_no) FROM system_auxiliary_type_preset_version WHERE " + DEFAULT_RECORD)
    Long latestVersion();

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT defaults_json FROM system_auxiliary_type_preset_version WHERE " + DEFAULT_RECORD + " AND version_no = #{version}")
    String readDefaults(@Param("version") long version);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT defaults_json FROM system_auxiliary_type_preset_version WHERE " + DEFAULT_RECORD + " AND version_no = #{version} FOR SHARE")
    String lockDefaults(@Param("version") long version);

    @Insert("""
        INSERT INTO system_auxiliary_type_preset_version
            (record_type, template_id, template_code, version_no, defaults_json, created_at_utc)
        VALUES ('AUX_TYPE_DEFAULT', 0, 'AUXILIARY_TYPES', #{version}, CAST(#{defaults} AS JSON), UTC_TIMESTAMP(6))
        """)
    int appendVersion(@Param("version") long version, @Param("defaults") String defaults);

    @Select("SELECT UUID_SHORT()")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    BigInteger allocateAuditId();

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT guard_id FROM platform_audit_identity_guard ORDER BY guard_id FOR UPDATE")
    List<Integer> lockAuditGuard();

    record Audit(long eventId, long actorId, byte[] username, String realName, String clientIp,
                 byte[] dimCode, String beforeState, String afterState) {}

    @Insert("""
        INSERT INTO platform_business_audit_event
          (event_id, event_schema_version, actor_kind, operator_user_id, operator_username,
           operator_real_name, client_ip, module_code, action_type, target_type, target_code,
           result_code, change_summary, before_state, after_state, occurred_at_iso)
        VALUES (#{row.eventId}, 1, 'PLATFORM_USER', #{row.actorId}, #{row.username},
          #{row.realName,jdbcType=LONGVARCHAR}, #{row.clientIp}, '05', '平台预置维度默认启停',
          '预置维度类型', #{row.dimCode}, 'SUCCESS', '修改预置维度默认启停',
          CAST(#{row.beforeState} AS JSON), CAST(#{row.afterState} AS JSON),
          DATE_FORMAT(UTC_TIMESTAMP(), '%Y-%m-%dT%H:%i:%sZ'))
        """)
    int appendAudit(@Param("row") Audit row);
}
