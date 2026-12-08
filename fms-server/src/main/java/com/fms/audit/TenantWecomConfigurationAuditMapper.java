package com.fms.audit;

import java.math.BigInteger;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 仅企微配置来源证明可调用的固定编号与事件追加，不复用普通业务写scope。 */
@Mapper
public interface TenantWecomConfigurationAuditMapper {
    String SOURCE_COMPARISON_SCOPE = """
        <script>
        <bind name="checked" value="@com.fms.audit.TenantWecomConfigurationAuditWriter@requireSourceComparison(scope)"/>
        """;

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.audit.TenantWecomConfigurationAuditWriter@requireAllocation(scope)"/>
        SELECT UUID_SHORT()
        </script>
        """)
    BigInteger allocateId(@Param("scope") TenantWecomConfigurationAuditWriter.Append scope);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.audit.TenantWecomConfigurationAuditWriter@requireIdentityLock(scope)"/>
        SELECT guard_id FROM `${checked.auditIdentityGuardTable}` ORDER BY guard_id FOR UPDATE
        </script>
        """)
    List<Integer> lockIdentity(@Param("scope") TenantWecomConfigurationAuditWriter.Append scope);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select(SOURCE_COMPARISON_SCOPE + "<bind name=\"eventTable\" value=\"checked.auditEventTable\"/>"
        + TenantAuditSourceComparison.ONLINE_SQL + "</script>")
    List<TenantAuditEventRow.StoredEvent> sourceCandidates(@Param("scope") TenantWecomConfigurationAuditWriter.Append scope,
        @Param("afterEventId") Long afterEventId);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select(SOURCE_COMPARISON_SCOPE + TenantAuditSourceComparison.ARCHIVE_SQL + "</script>")
    List<TenantAuditSourceComparison.ArchiveCandidate> archivedSources(
        @Param("scope") TenantWecomConfigurationAuditWriter.Append scope,
        @Param("cursor") TenantAuditSourceComparison.ArchiveCandidate cursor);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.audit.TenantWecomConfigurationAuditWriter@requireAppend(scope,row)"/>
        <bind name="source" value="checked.sourceColumns"/>
        INSERT INTO `${checked.auditEventTable}`
          (event_id,event_schema_version,tenant_code,tenant_name,actor_kind,operator_user_id,operator_username,operator_real_name,client_ip,
           module_code,action_type,target_type,target_code,change_summary,before_snapshot,after_snapshot,cross_tenant,source_tenant_code,occurred_at_iso,
           source_namespace,source_event_key,source_subevent_present,source_identity_hash)
        VALUES (#{row.eventId,jdbcType=BIGINT},1,#{row.tenantCode,jdbcType=VARCHAR},#{row.tenantName,jdbcType=VARCHAR},
          #{row.actorKind,jdbcType=VARCHAR},#{row.operatorUserId,jdbcType=BIGINT},#{row.operatorUsername,jdbcType=VARCHAR},
          #{row.operatorRealName,jdbcType=LONGVARCHAR},#{row.clientIp,jdbcType=VARCHAR},#{row.moduleCode,jdbcType=VARCHAR},
          #{row.actionType,jdbcType=VARCHAR},#{row.targetType,jdbcType=VARCHAR},#{row.targetCode,jdbcType=VARCHAR},
          #{row.changeSummary,jdbcType=VARCHAR},#{row.beforeSnapshot,jdbcType=LONGVARCHAR},#{row.afterSnapshot,jdbcType=LONGVARCHAR},
          #{row.crossTenant,jdbcType=TINYINT},#{row.sourceTenantCode,jdbcType=VARCHAR},#{row.occurredAtIso,jdbcType=CHAR},
          #{source.namespace,jdbcType=VARBINARY},#{source.eventKey,jdbcType=LONGVARBINARY},
          #{source.subeventPresent,jdbcType=TINYINT},#{source.identityHash,jdbcType=BINARY})
        </script>
        """)
    int append(@Param("scope") TenantWecomConfigurationAuditWriter.Append scope,@Param("row") TenantAuditEventRow row);
}
