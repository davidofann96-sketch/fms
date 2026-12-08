package com.fms.tenant;

import com.fms.audit.TenantAuditSourceComparison;
import java.math.BigInteger;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 平台企业管理的固定业务审计SQL。 */
@Mapper
interface PlatformTenantBusinessAuditMapper {
    int CANDIDATE_PAGE_SIZE = 128;

    record Row(long eventId, long operatorUserId, byte[] operatorUsername, String operatorRealName,
        String clientIp, String actionType, String targetType, byte[] targetCode, String changeSummary,
        String beforeState, String afterState, String occurredAtIso, byte[] sourceNamespace, byte[] sourceEventKey,
        Integer sourceSubeventPresent, byte[] sourceSubeventKey, byte[] sourceIdentityHash) { }

    record StoredRow(Long eventId, Integer schemaVersion, String actorKind, Long operatorUserId,
        byte[] operatorUsername, String operatorRealName, String clientIp, String moduleCode, String actionType,
        String targetType, byte[] targetCode, String resultCode, String changeSummary, String beforeState,
        String afterState, byte[] traceId, String occurredAtIso, LocalDateTime createTime, byte[] sourceNamespace,
        byte[] sourceEventKey, Integer sourceSubeventPresent, byte[] sourceSubeventKey, byte[] sourceIdentityHash) { }

    String EVENT_COLUMNS = " event_id AS eventId,event_schema_version AS schemaVersion,actor_kind AS actorKind,"
        + "operator_user_id AS operatorUserId,operator_username AS operatorUsername,operator_real_name AS operatorRealName,"
        + "client_ip AS clientIp,module_code AS moduleCode,action_type AS actionType,target_type AS targetType,"
        + "target_code AS targetCode,result_code AS resultCode,change_summary AS changeSummary,"
        + "CAST(before_state AS CHAR) AS beforeState,CAST(after_state AS CHAR) AS afterState,trace_id AS traceId,"
        + "occurred_at_iso AS occurredAtIso,create_time AS createTime,source_namespace AS sourceNamespace,"
        + "source_event_key AS sourceEventKey,source_subevent_present AS sourceSubeventPresent,"
        + "source_subevent_key AS sourceSubeventKey,source_identity_hash AS sourceIdentityHash ";

    String ONLINE_CANDIDATES_TAIL = " <if test=\"afterEventId != null\">AND event_id &gt; #{afterEventId,jdbcType=BIGINT}</if>"
        + " ORDER BY event_id LIMIT " + CANDIDATE_PAGE_SIZE;

    String PARENT_EVENT_CANDIDATES_SQL = " SELECT " + EVENT_COLUMNS
        + " FROM platform_business_audit_event WHERE source_identity_hash=#{row.sourceIdentityHash,jdbcType=BINARY}"
        + ONLINE_CANDIDATES_TAIL;

    String INVALID_SOURCE_PARTS_SQL = """
        source_namespace IS NULL
        OR CONVERT(HEX(source_namespace) USING ascii) NOT REGEXP '^([0-7][0-9A-F]){1,128}$'
        OR source_event_key IS NULL OR source_subevent_present IS NULL
        OR source_subevent_present NOT IN (0, 1)
        OR (source_subevent_present=0 AND source_subevent_key IS NOT NULL)
        OR (source_subevent_present=1 AND source_subevent_key IS NULL)
        """;

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.PlatformTenantBusinessAuditWriter$Scope@requireForAllocation(scope)\"/> SELECT UUID_SHORT()</script>")
    BigInteger allocate(@Param("scope") PlatformTenantBusinessAuditWriter.Scope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.PlatformTenantBusinessAuditWriter$Scope@requireForIdentityLock(scope)\"/>"
        + " SELECT guard_id FROM platform_audit_identity_guard ORDER BY guard_id FOR UPDATE</script>")
    List<Integer> lockIdentity(@Param("scope") PlatformTenantBusinessAuditWriter.Scope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.PlatformTenantBusinessAuditWriter$Scope@requireForCandidateQuery(scope,hash)\"/>"
        + " SELECT " + EVENT_COLUMNS + " FROM platform_business_audit_event WHERE source_identity_hash=#{hash,jdbcType=BINARY}"
        + ONLINE_CANDIDATES_TAIL + "</script>")
    List<StoredRow> candidates(@Param("scope") PlatformTenantBusinessAuditWriter.Scope scope, @Param("hash") byte[] hash,
        @Param("afterEventId") Long afterEventId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.PlatformTenantBusinessAuditWriter$Scope@requireForArchiveComparison(scope)\"/>"
        + TenantAuditSourceComparison.ARCHIVE_SQL + "</script>")
    List<TenantAuditSourceComparison.ArchiveCandidate> archivedCandidates(
        @Param("scope") PlatformTenantBusinessAuditWriter.Scope scope,
        @Param("cursor") TenantAuditSourceComparison.ArchiveCandidate cursor);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.PlatformTenantBusinessAuditWriter$Scope@requireForInsert(scope,row)"/>
        INSERT INTO platform_business_audit_event
          (event_id,event_schema_version,actor_kind,operator_user_id,operator_username,operator_real_name,client_ip,
           module_code,action_type,target_type,target_code,result_code,change_summary,before_state,after_state,occurred_at_iso,
           source_namespace,source_event_key,source_subevent_present,source_subevent_key,source_identity_hash)
        VALUES (#{row.eventId,jdbcType=BIGINT},1,'PLATFORM_USER',#{row.operatorUserId,jdbcType=BIGINT},
          #{row.operatorUsername,jdbcType=VARBINARY},#{row.operatorRealName,jdbcType=LONGVARCHAR},#{row.clientIp,jdbcType=VARCHAR},
          '01',#{row.actionType,jdbcType=VARCHAR},#{row.targetType,jdbcType=VARCHAR},#{row.targetCode,jdbcType=VARBINARY},'SUCCESS',
          #{row.changeSummary,jdbcType=VARCHAR},CAST(#{row.beforeState,jdbcType=LONGVARCHAR} AS JSON),
          CAST(#{row.afterState,jdbcType=LONGVARCHAR} AS JSON),#{row.occurredAtIso,jdbcType=CHAR},
          #{row.sourceNamespace,jdbcType=VARBINARY},#{row.sourceEventKey,jdbcType=LONGVARBINARY},
          #{row.sourceSubeventPresent,jdbcType=TINYINT},#{row.sourceSubeventKey,jdbcType=LONGVARBINARY},
          #{row.sourceIdentityHash,jdbcType=BINARY})
        </script>
        """)
    int append(@Param("scope") PlatformTenantBusinessAuditWriter.Scope scope, @Param("row") Row row);
}
