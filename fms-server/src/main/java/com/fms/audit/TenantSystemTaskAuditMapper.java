package com.fms.audit;

import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.CrossAuthorizationExpirationAuditAppendScope;
import com.fms.tenant.TenantTableRouteService.ScheduledTaskScope;
import java.math.BigInteger;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 两种既有定时任务在本阶段事务内的固定事件追加。 */
@Mapper
interface TenantSystemTaskAuditMapper {
    String SOURCE_COMPARISON_SCOPE = """
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ScheduledTaskScope@requireForAuditComparison(scope)"/>
        """;
    String EXPIRATION_SOURCE_COMPARISON_SCOPE = """
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$CrossAuthorizationExpirationAuditAppendScope@requireForIdentityComparison(scope)"/>
        """;

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.TenantTableRouteService$CrossAuthorizationExpirationAuditAppendScope@requireForIdentityLock(scope)\"/>"
        + " SELECT guard_id FROM `${checked.auditIdentityGuardTable}` ORDER BY guard_id FOR UPDATE</script>")
    List<Integer> lockCrossAuthorizationIdentity(
        @Param("scope") TenantTableRouteService.CrossAuthorizationExpirationAuditAppendScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(EXPIRATION_SOURCE_COMPARISON_SCOPE + "<bind name=\"eventTable\" value=\"checked.auditEventTable\"/>"
        + TenantAuditSourceComparison.ONLINE_SQL + "</script>")
    List<TenantAuditEventRow.StoredEvent> findExpirationSourceCandidates(
        @Param("scope") CrossAuthorizationExpirationAuditAppendScope scope, @Param("afterEventId") Long afterEventId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(EXPIRATION_SOURCE_COMPARISON_SCOPE + TenantAuditSourceComparison.ARCHIVE_SQL + "</script>")
    List<TenantAuditSourceComparison.ArchiveCandidate> findArchivedExpirationSources(
        @Param("scope") CrossAuthorizationExpirationAuditAppendScope scope,
        @Param("cursor") TenantAuditSourceComparison.ArchiveCandidate cursor);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.TenantTableRouteService$ScheduledTaskScope@requireForAuditIdentityLock(scope)\"/>"
        + " SELECT guard_id FROM `${checked.auditIdentityGuardTable}` ORDER BY guard_id FOR UPDATE</script>")
    List<Integer> lockIdentity(@Param("scope") ScheduledTaskScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(SOURCE_COMPARISON_SCOPE + "<bind name=\"eventTable\" value=\"checked.auditEventTable\"/>"
        + TenantAuditSourceComparison.ONLINE_SQL + "</script>")
    List<TenantAuditEventRow.StoredEvent> findSourceCandidates(@Param("scope") ScheduledTaskScope scope,
        @Param("afterEventId") Long afterEventId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(SOURCE_COMPARISON_SCOPE + TenantAuditSourceComparison.ARCHIVE_SQL + "</script>")
    List<TenantAuditSourceComparison.ArchiveCandidate> findArchivedSources(@Param("scope") ScheduledTaskScope scope,
        @Param("cursor") TenantAuditSourceComparison.ArchiveCandidate cursor);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.audit.TenantSystemTaskAuditMapper$Guard@requireScope(scope)\"/>"
        + " SELECT UUID_SHORT()</script>")
    BigInteger allocateId(@Param("scope") ScheduledTaskScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.audit.TenantSystemTaskAuditMapper$Guard@requireCrossAuthorizationScope(scope)\"/>"
        + " SELECT UUID_SHORT()</script>")
    BigInteger allocateCrossAuthorizationId(
        @Param("scope") TenantTableRouteService.CrossAuthorizationExpirationAuditAppendScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.audit.TenantSystemTaskAuditMapper$Guard@requireRow(scope,row)"/>
        <bind name="source" value="checked.sourceColumns"/>
        INSERT INTO `${checked.auditEventTable}`
          (event_id,event_schema_version,tenant_code,tenant_name,actor_kind,operator_user_id,operator_username,
           operator_real_name,client_ip,module_code,action_type,target_type,target_code,
           change_summary,before_snapshot,after_snapshot,cross_tenant,source_tenant_code,occurred_at_iso,
           source_namespace,source_event_key,source_subevent_present,source_subevent_key,source_identity_hash)
        VALUES
          (#{row.eventId},1,#{row.tenantCode},#{row.tenantName},'SYSTEM_TASK',NULL,'system',NULL,NULL,
           #{row.moduleCode},#{row.actionType},#{row.targetType},#{row.targetCode},#{row.changeSummary},
           #{row.beforeSnapshot,jdbcType=VARCHAR},#{row.afterSnapshot,jdbcType=VARCHAR},0,NULL,#{row.occurredAtIso},
           #{source.namespace,jdbcType=VARBINARY},#{source.eventKey,jdbcType=LONGVARBINARY},
           #{source.subeventPresent,jdbcType=TINYINT},#{source.subeventKey,jdbcType=LONGVARBINARY},
           #{source.identityHash,jdbcType=BINARY})
        </script>
        """)
    int append(@Param("scope") ScheduledTaskScope scope, @Param("row") TenantAuditEventRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.audit.TenantSystemTaskAuditMapper$Guard@requireCrossAuthorizationRow(scope,row)"/>
        <bind name="source" value="checked.sourceColumns"/>
        INSERT INTO `${checked.auditEventTable}`
          (event_id,event_schema_version,tenant_code,tenant_name,actor_kind,operator_user_id,operator_username,
           operator_real_name,client_ip,module_code,action_type,target_type,target_code,
           change_summary,before_snapshot,after_snapshot,cross_tenant,source_tenant_code,occurred_at_iso,
           source_namespace,source_event_key,source_subevent_present,source_subevent_key,source_identity_hash)
        VALUES
          (#{row.eventId},1,#{row.tenantCode},#{row.tenantName},'SYSTEM_TASK',NULL,'system',NULL,NULL,
           '13',#{row.actionType},'跨企业授权',#{row.targetCode},#{row.changeSummary},
           #{row.beforeSnapshot,jdbcType=VARCHAR},#{row.afterSnapshot,jdbcType=VARCHAR},0,NULL,#{row.occurredAtIso},
           #{source.namespace,jdbcType=VARBINARY},#{source.eventKey,jdbcType=LONGVARBINARY},
           #{source.subeventPresent,jdbcType=TINYINT},#{source.subeventKey,jdbcType=LONGVARBINARY},#{source.identityHash,jdbcType=BINARY})
        </script>
        """)
    int appendCrossAuthorization(
        @Param("scope") TenantTableRouteService.CrossAuthorizationExpirationAuditAppendScope scope,
        @Param("row") TenantAuditEventRow row);

    final class Guard {
        private Guard() {}

        public static ScheduledTaskScope requireScope(ScheduledTaskScope scope) {
            if (scope == null) throw new IllegalArgumentException("系统任务审计能力不能为空");
            ScheduledTaskScope.requireForAuditSql(scope);
            scope.getAuditEventTable();
            return scope;
        }

        public static TenantTableRouteService.CrossAuthorizationExpirationAuditAppendScope requireCrossAuthorizationScope(
            TenantTableRouteService.CrossAuthorizationExpirationAuditAppendScope scope) {
            if (scope == null) throw new IllegalArgumentException("模块13到期审计能力不能为空");
            TenantTableRouteService.CrossAuthorizationExpirationAuditAppendScope.requireForAllocation(scope);
            scope.getAuditEventTable();
            return scope;
        }

        public static TenantTableRouteService.CrossAuthorizationExpirationAuditAppendScope requireCrossAuthorizationRow(
            TenantTableRouteService.CrossAuthorizationExpirationAuditAppendScope scope, TenantAuditEventRow row) {
            if (scope == null) throw new IllegalArgumentException("模块13到期审计能力不能为空");
            TenantTableRouteService.CrossAuthorizationExpirationAuditAppendScope checked =
                TenantTableRouteService.CrossAuthorizationExpirationAuditAppendScope.requireForInsert(scope);
            checked.getAuditEventTable();
            if (row == null || !checked.getTenantCode().equals(row.tenantCode())
                || !checked.getTenantName().equals(row.tenantName())
                || !checked.getActionType().equals(row.actionType())
                || !checked.getTargetCode().equals(row.targetCode())
                || !checked.getChangeSummary().equals(row.changeSummary())
                || !checked.getBeforeSnapshot().equals(row.beforeSnapshot())
                || !checked.getAfterSnapshot().equals(row.afterSnapshot())
                || (checked.getOccurredAtIso() != null && !checked.getOccurredAtIso().equals(row.occurredAtIso()))
                || !"SYSTEM_TASK".equals(row.actorKind()) || row.operatorUserId() != null
                || !"system".equals(row.operatorUsername()) || row.operatorRealName() != null || row.clientIp() != null
                || !"13".equals(row.moduleCode()) || !"跨企业授权".equals(row.targetType())
                || !Integer.valueOf(0).equals(row.crossTenant()) || row.sourceTenantCode() != null
                || !row.targetCode().matches("[1-9][0-9]*")) {
                throw new IllegalArgumentException("模块13到期审计行与真实到期任务能力不一致");
            }
            return checked;
        }

        public static ScheduledTaskScope requireRow(ScheduledTaskScope scope, TenantAuditEventRow row) {
            ScheduledTaskScope checked = ScheduledTaskScope.requireForAuditInsert(scope, row);
            checked.getAuditEventTable();
            if (row == null || !checked.getTenantCode().equals(row.tenantCode())
                || !checked.getTenantName().equals(row.tenantName())
                || !"SYSTEM_TASK".equals(row.actorKind()) || !"system".equals(row.operatorUsername())
                || row.operatorUserId() != null || row.operatorRealName() != null || row.clientIp() != null
                || !Integer.valueOf(0).equals(row.crossTenant()) || row.sourceTenantCode() != null) {
                throw new IllegalArgumentException("系统任务审计行与真实任务能力不一致");
            }
            return checked;
        }
    }
}
