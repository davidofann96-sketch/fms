package com.fms.audit;

import com.fms.tenant.TenantTableRouteService;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 普通home业务审计的固定编号查询与两种固定事件追加；不继承通用Mapper。 */
@Mapper
interface TenantBusinessAuditMapper {
    String SOURCE_COMPARISON_SCOPE = """
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$BusinessAuditAppendScope@requireForIdentityComparisonSql(scope)"/>
        """;
    String CROSS_AUTHORIZATION_SOURCE_COMPARISON_SCOPE = """
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$CrossAuthorizationAuditAppendScope@requireForIdentityComparison(scope)"/>
        """;
    String MANAGEMENT_SOURCE_COMPARISON_SCOPE = """
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$ManagementAuditAppendScope@requireForIdentityComparison(scope)"/>
        """;
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedScope\" value=\"@com.fms.tenant.TenantTableRouteService$FailureAuditAppendScope@requireForSql(scope)\"/>"
        + " SELECT guard_id FROM `${checkedScope.auditIdentityGuardTable}` ORDER BY guard_id FOR UPDATE</script>")
    java.util.List<Integer> lockFailureIdentity(@Param("scope") TenantTableRouteService.FailureAuditAppendScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedScope\" value=\"@com.fms.tenant.TenantTableRouteService$CrossAuthorizationAuditAppendScope@requireForIdentityLock(scope)\"/>"
        + " SELECT guard_id FROM `${checkedScope.auditIdentityGuardTable}` ORDER BY guard_id FOR UPDATE</script>")
    java.util.List<Integer> lockCrossAuthorizationIdentity(
        @Param("scope") TenantTableRouteService.CrossAuthorizationAuditAppendScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(CROSS_AUTHORIZATION_SOURCE_COMPARISON_SCOPE + "<bind name=\"eventTable\" value=\"checked.auditEventTable\"/>"
        + TenantAuditSourceComparison.ONLINE_SQL + "</script>")
    List<TenantAuditEventRow.StoredEvent> findCrossAuthorizationSourceCandidates(
        @Param("scope") TenantTableRouteService.CrossAuthorizationAuditAppendScope scope,
        @Param("afterEventId") Long afterEventId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(CROSS_AUTHORIZATION_SOURCE_COMPARISON_SCOPE + TenantAuditSourceComparison.ARCHIVE_SQL + "</script>")
    List<TenantAuditSourceComparison.ArchiveCandidate> findArchivedCrossAuthorizationSources(
        @Param("scope") TenantTableRouteService.CrossAuthorizationAuditAppendScope scope,
        @Param("cursor") TenantAuditSourceComparison.ArchiveCandidate cursor);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedScope\" value=\"@com.fms.audit.TenantBusinessAuditMapper$Guard@requireBusinessScope(scope)\"/>"
        + " SELECT guard_id FROM `${checkedScope.auditIdentityGuardTable}` ORDER BY guard_id FOR UPDATE</script>")
    java.util.List<Integer> lockBusinessIdentity(@Param("scope") TenantTableRouteService.BusinessAuditAppendScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(SOURCE_COMPARISON_SCOPE + "<bind name=\"eventTable\" value=\"checked.auditEventTable\"/>"
        + TenantAuditSourceComparison.ONLINE_SQL + "</script>")
    List<TenantAuditEventRow.StoredEvent> findBusinessSourceCandidates(
        @Param("scope") TenantTableRouteService.BusinessAuditAppendScope scope, @Param("afterEventId") Long afterEventId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(SOURCE_COMPARISON_SCOPE + TenantAuditSourceComparison.ARCHIVE_SQL + "</script>")
    List<TenantAuditSourceComparison.ArchiveCandidate> findArchivedBusinessSources(
        @Param("scope") TenantTableRouteService.BusinessAuditAppendScope scope,
        @Param("cursor") TenantAuditSourceComparison.ArchiveCandidate cursor);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedScope\" value=\"@com.fms.audit.TenantBusinessAuditMapper$Guard@requireManagementIdentityScope(scope)\"/>"
        + " SELECT guard_id FROM `${checkedScope.auditIdentityGuardTable}` ORDER BY guard_id FOR UPDATE</script>")
    java.util.List<Integer> lockManagementIdentity(@Param("scope") TenantTableRouteService.ManagementAuditAppendScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(MANAGEMENT_SOURCE_COMPARISON_SCOPE + "<bind name=\"eventTable\" value=\"checked.comparisonEventTable\"/>"
        + TenantAuditSourceComparison.ONLINE_SQL + "</script>")
    List<TenantAuditEventRow.StoredEvent> findManagementSourceCandidates(
        @Param("scope") TenantTableRouteService.ManagementAuditAppendScope scope, @Param("afterEventId") Long afterEventId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(MANAGEMENT_SOURCE_COMPARISON_SCOPE + TenantAuditSourceComparison.ARCHIVE_SQL + "</script>")
    List<TenantAuditSourceComparison.ArchiveCandidate> findArchivedManagementSources(
        @Param("scope") TenantTableRouteService.ManagementAuditAppendScope scope,
        @Param("cursor") TenantAuditSourceComparison.ArchiveCandidate cursor);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedScope\" value=\"@com.fms.tenant.TenantTableRouteService$ReportInitializationScope@requireForAuditIdentityLock(scope)\"/>"
        + " SELECT guard_id FROM `${checkedScope.auditIdentityGuardTable}` ORDER BY guard_id FOR UPDATE</script>")
    java.util.List<Integer> lockReportInitializationIdentity(@Param("scope") TenantTableRouteService.ReportInitializationScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedScope\" value=\"@com.fms.audit.TenantBusinessAuditMapper$Guard@requireBusinessScope(scope)\"/>"
        + " SELECT UUID_SHORT()</script>")
    java.math.BigInteger allocateId(
        @Param("scope") TenantTableRouteService.BusinessAuditAppendScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedScope\" value=\"@com.fms.tenant.TenantTableRouteService$ReportInitializationScope@requireForAuditAllocation(scope)\"/>"
        + " SELECT UUID_SHORT()</script>")
    java.math.BigInteger allocateReportInitializationId(
        @Param("scope") TenantTableRouteService.ReportInitializationScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedScope\" value=\"@com.fms.audit.TenantBusinessAuditMapper$Guard@requireManagementScope(scope)\"/>"
        + " SELECT UUID_SHORT()</script>")
    java.math.BigInteger allocateManagementId(
        @Param("scope") TenantTableRouteService.ManagementAuditAppendScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedScope\" value=\"@com.fms.audit.TenantBusinessAuditMapper$Guard@requireCrossAuthorizationScope(scope)\"/>"
        + " SELECT UUID_SHORT()</script>")
    java.math.BigInteger allocateCrossAuthorizationId(
        @Param("scope") TenantTableRouteService.CrossAuthorizationAuditAppendScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("<script><bind name=\"checkedScope\" value=\"@com.fms.audit.TenantBusinessAuditMapper$Guard@requireSuccess(scope,row)\"/>"
        + " <bind name=\"source\" value=\"checkedScope.sourceColumns\"/>"
        + " INSERT INTO `${checkedScope.auditEventTable}` (event_id,event_schema_version,tenant_code,tenant_name,actor_kind,operator_user_id,operator_username,operator_real_name,client_ip,module_code,action_type,target_type,target_code,change_summary,before_snapshot,after_snapshot,cross_tenant,source_tenant_code,occurred_at_iso,source_namespace,source_event_key,source_subevent_present,source_subevent_key,source_identity_hash)"
        + " VALUES (#{row.eventId,jdbcType=BIGINT},1,#{row.tenantCode,jdbcType=VARCHAR},#{row.tenantName,jdbcType=VARCHAR},#{row.actorKind,jdbcType=VARCHAR},#{row.operatorUserId,jdbcType=BIGINT},#{row.operatorUsername,jdbcType=VARCHAR},#{row.operatorRealName,jdbcType=VARCHAR},#{row.clientIp,jdbcType=VARCHAR},#{row.moduleCode,jdbcType=VARCHAR},#{row.actionType,jdbcType=VARCHAR},#{row.targetType,jdbcType=VARCHAR},#{row.targetCode,jdbcType=VARCHAR},#{row.changeSummary,jdbcType=VARCHAR},#{row.beforeSnapshot,jdbcType=VARCHAR},#{row.afterSnapshot,jdbcType=VARCHAR},#{row.crossTenant,jdbcType=TINYINT},#{row.sourceTenantCode,jdbcType=VARCHAR},#{row.occurredAtIso,jdbcType=VARCHAR},"
        + " #{source.namespace,jdbcType=VARBINARY},#{source.eventKey,jdbcType=LONGVARBINARY},#{source.subeventPresent,jdbcType=TINYINT},#{source.subeventKey,jdbcType=LONGVARBINARY},#{source.identityHash,jdbcType=BINARY})</script>")
    int appendSuccess(@Param("scope") TenantTableRouteService.BusinessAuditAppendScope scope,
        @Param("row") TenantAuditEventRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("<script><bind name=\"checkedScope\" value=\"@com.fms.tenant.TenantTableRouteService$ReportInitializationScope@requireForAuditInsert(scope,row)\"/>"
        + " INSERT INTO `${checkedScope.auditEventTableForInsert}` (event_id,event_schema_version,tenant_code,tenant_name,actor_kind,operator_user_id,operator_username,operator_real_name,client_ip,module_code,action_type,target_type,target_code,change_summary,before_snapshot,after_snapshot,cross_tenant,source_tenant_code,occurred_at_iso)"
        + " VALUES (#{row.eventId,jdbcType=BIGINT},1,#{row.tenantCode,jdbcType=VARCHAR},#{row.tenantName,jdbcType=VARCHAR},#{row.actorKind,jdbcType=VARCHAR},#{row.operatorUserId,jdbcType=BIGINT},#{row.operatorUsername,jdbcType=VARCHAR},#{row.operatorRealName,jdbcType=VARCHAR},#{row.clientIp,jdbcType=VARCHAR},#{row.moduleCode,jdbcType=VARCHAR},#{row.actionType,jdbcType=VARCHAR},#{row.targetType,jdbcType=VARCHAR},#{row.targetCode,jdbcType=VARCHAR},#{row.changeSummary,jdbcType=VARCHAR},#{row.beforeSnapshot,jdbcType=VARCHAR},#{row.afterSnapshot,jdbcType=VARCHAR},#{row.crossTenant,jdbcType=TINYINT},#{row.sourceTenantCode,jdbcType=VARCHAR},#{row.occurredAtIso,jdbcType=VARCHAR})</script>")
    int appendReportInitializationSuccess(
        @Param("scope") TenantTableRouteService.ReportInitializationScope scope,
        @Param("row") TenantAuditEventRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedScope" value="@com.fms.audit.TenantBusinessAuditMapper$Guard@requireManagementSuccess(scope,row)"/>
        <bind name="source" value="checkedScope.sourceColumns"/>
        INSERT INTO `${checkedScope.auditEventTable}`
          (event_id,event_schema_version,tenant_code,tenant_name,actor_kind,operator_user_id,operator_username,
           operator_real_name,client_ip,module_code,action_type,target_type,target_code,change_summary,
           before_snapshot,after_snapshot,cross_tenant,source_tenant_code,occurred_at_iso,
           source_namespace,source_event_key,source_subevent_present,source_identity_hash)
        VALUES
          (#{row.eventId,jdbcType=BIGINT},1,#{row.tenantCode,jdbcType=VARCHAR},#{row.tenantName,jdbcType=VARCHAR},
           #{row.actorKind,jdbcType=VARCHAR},#{row.operatorUserId,jdbcType=BIGINT},#{row.operatorUsername,jdbcType=VARCHAR},
           #{row.operatorRealName,jdbcType=VARCHAR},#{row.clientIp,jdbcType=VARCHAR},#{row.moduleCode,jdbcType=VARCHAR},
           #{row.actionType,jdbcType=VARCHAR},#{row.targetType,jdbcType=VARCHAR},#{row.targetCode,jdbcType=VARCHAR},
           #{row.changeSummary,jdbcType=VARCHAR},#{row.beforeSnapshot,jdbcType=VARCHAR},#{row.afterSnapshot,jdbcType=VARCHAR},
           #{row.crossTenant,jdbcType=TINYINT},#{row.sourceTenantCode,jdbcType=VARCHAR},#{row.occurredAtIso,jdbcType=VARCHAR},
           #{source.namespace,jdbcType=VARBINARY},#{source.eventKey,jdbcType=LONGVARBINARY},
           #{source.subeventPresent,jdbcType=TINYINT},#{source.identityHash,jdbcType=BINARY})
        </script>
        """)
    int appendManagementSuccess(@Param("scope") TenantTableRouteService.ManagementAuditAppendScope scope,
        @Param("row") TenantAuditEventRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedScope" value="@com.fms.audit.TenantBusinessAuditMapper$Guard@requireCrossAuthorizationSuccess(scope,row)"/>
        <bind name="source" value="checkedScope.sourceColumns"/>
        INSERT INTO `${checkedScope.auditEventTable}`
          (event_id,event_schema_version,tenant_code,tenant_name,actor_kind,operator_user_id,operator_username,operator_real_name,
           client_ip,module_code,action_type,target_type,target_code,change_summary,before_snapshot,after_snapshot,
           cross_tenant,source_tenant_code,occurred_at_iso,source_namespace,source_event_key,
           source_subevent_present,source_subevent_key,source_identity_hash)
        VALUES
          (#{row.eventId,jdbcType=BIGINT},1,#{row.tenantCode,jdbcType=VARCHAR},#{row.tenantName,jdbcType=VARCHAR},
           #{row.actorKind,jdbcType=VARCHAR},#{row.operatorUserId,jdbcType=BIGINT},#{row.operatorUsername,jdbcType=VARCHAR},
           #{row.operatorRealName,jdbcType=VARCHAR},#{row.clientIp,jdbcType=VARCHAR},#{row.moduleCode,jdbcType=VARCHAR},
           #{row.actionType,jdbcType=VARCHAR},#{row.targetType,jdbcType=VARCHAR},#{row.targetCode,jdbcType=VARCHAR},
           #{row.changeSummary,jdbcType=VARCHAR},#{row.beforeSnapshot,jdbcType=VARCHAR},#{row.afterSnapshot,jdbcType=VARCHAR},
           #{row.crossTenant,jdbcType=TINYINT},#{row.sourceTenantCode,jdbcType=VARCHAR},#{row.occurredAtIso,jdbcType=VARCHAR},
           #{source.namespace,jdbcType=VARBINARY},#{source.eventKey,jdbcType=LONGVARBINARY},
           #{source.subeventPresent,jdbcType=TINYINT},#{source.subeventKey,jdbcType=LONGVARBINARY},#{source.identityHash,jdbcType=BINARY})
        </script>
        """)
    int appendCrossAuthorizationSuccess(
        @Param("scope") TenantTableRouteService.CrossAuthorizationAuditAppendScope scope,
        @Param("row") TenantAuditEventRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("<script><bind name=\"checkedScope\" value=\"@com.fms.audit.TenantBusinessAuditMapper$Guard@requireFailureScope(scope,row)\"/>"
        + " INSERT INTO `${checkedScope.auditEventTable}` (event_id,event_schema_version,tenant_code,tenant_name,actor_kind,operator_user_id,operator_username,operator_real_name,client_ip,module_code,action_type,target_type,target_code,change_summary,before_snapshot,after_snapshot,cross_tenant,source_tenant_code,occurred_at_iso)"
        + " VALUES (#{row.eventId,jdbcType=BIGINT},1,#{row.tenantCode,jdbcType=VARCHAR},#{row.tenantName,jdbcType=VARCHAR},#{row.actorKind,jdbcType=VARCHAR},#{row.operatorUserId,jdbcType=BIGINT},#{row.operatorUsername,jdbcType=VARCHAR},#{row.operatorRealName,jdbcType=VARCHAR},#{row.clientIp,jdbcType=VARCHAR},#{row.moduleCode,jdbcType=VARCHAR},#{row.actionType,jdbcType=VARCHAR},#{row.targetType,jdbcType=VARCHAR},#{row.targetCode,jdbcType=VARCHAR},#{row.changeSummary,jdbcType=VARCHAR},#{row.beforeSnapshot,jdbcType=VARCHAR},#{row.afterSnapshot,jdbcType=VARCHAR},#{row.crossTenant,jdbcType=TINYINT},#{row.sourceTenantCode,jdbcType=VARCHAR},#{row.occurredAtIso,jdbcType=VARCHAR})</script>")
    int appendFailure(@Param("scope") TenantTableRouteService.FailureAuditAppendScope scope,
        @Param("row") TenantAuditEventRow row);

    /** OGNL SQL门禁只返回经当前绑定证明核实的固定审计scope。 */
    final class Guard {
        private Guard() {}

        public static TenantTableRouteService.ManagementAuditAppendScope requireManagementIdentityScope(
            TenantTableRouteService.ManagementAuditAppendScope scope) {
            return TenantTableRouteService.ManagementAuditAppendScope.requireForIdentityLock(scope);
        }

        public static TenantTableRouteService.BusinessAuditAppendScope requireBusinessScope(
            TenantTableRouteService.BusinessAuditAppendScope scope) {
            if (scope == null) throw new IllegalArgumentException("普通企业审计追加能力不能为空");
            TenantTableRouteService.BusinessAuditAppendScope checked =
                TenantTableRouteService.BusinessAuditAppendScope.requireForSql(scope);
            if (checked.getAuditEventTable() == null || checked.getAuditEventTable().isBlank()) {
                throw new IllegalStateException("普通企业固定审计表不可用");
            }
            return checked;
        }

        public static TenantTableRouteService.BusinessAuditAppendScope requireSuccess(
            TenantTableRouteService.BusinessAuditAppendScope scope, TenantAuditEventRow row) {
            TenantTableRouteService.BusinessAuditAppendScope checked = requireBusinessScope(scope);
            requireOrdinaryHomeRow(checked.getTenantCode(), row);
            return checked;
        }

        public static TenantTableRouteService.ManagementAuditAppendScope requireManagementScope(
            TenantTableRouteService.ManagementAuditAppendScope scope) {
            if (scope == null) throw new IllegalArgumentException("身份管理审计追加能力不能为空");
            TenantTableRouteService.ManagementAuditAppendScope checked =
                TenantTableRouteService.ManagementAuditAppendScope.requireForSql(scope);
            if (checked.getAuditEventTable() == null || checked.getAuditEventTable().isBlank()) {
                throw new IllegalStateException("身份管理固定审计表不可用");
            }
            return checked;
        }

        public static TenantTableRouteService.CrossAuthorizationAuditAppendScope requireCrossAuthorizationScope(
            TenantTableRouteService.CrossAuthorizationAuditAppendScope scope) {
            if (scope == null) throw new IllegalArgumentException("模块13审计追加能力不能为空");
            TenantTableRouteService.CrossAuthorizationAuditAppendScope checked =
                TenantTableRouteService.CrossAuthorizationAuditAppendScope.requireForAllocation(scope);
            if (checked.getAuditEventTable() == null || checked.getAuditEventTable().isBlank()) {
                throw new IllegalStateException("模块13固定企业审计表不可用");
            }
            return checked;
        }

        public static TenantTableRouteService.CrossAuthorizationAuditAppendScope requireCrossAuthorizationSuccess(
            TenantTableRouteService.CrossAuthorizationAuditAppendScope scope, TenantAuditEventRow row) {
            if (scope == null) throw new IllegalArgumentException("模块13审计追加能力不能为空");
            TenantTableRouteService.CrossAuthorizationAuditAppendScope checked =
                TenantTableRouteService.CrossAuthorizationAuditAppendScope.requireForInsert(scope);
            if (checked.getAuditEventTable() == null || checked.getAuditEventTable().isBlank()) {
                throw new IllegalStateException("模块13固定企业审计表不可用");
            }
            if (row == null || !checked.getTenantCode().equals(row.tenantCode())
                || !checked.getTenantName().equals(row.tenantName())
                || !checked.getActionType().equals(row.actionType())
                || !checked.getTargetCode().equals(row.targetCode())
                || !checked.getChangeSummary().equals(row.changeSummary())
                || !checked.getBeforeSnapshot().equals(row.beforeSnapshot())
                || !checked.getAfterSnapshot().equals(row.afterSnapshot())
                || (checked.getOccurredAtIso() != null && !checked.getOccurredAtIso().equals(row.occurredAtIso()))
                || !checked.getModuleCode().equals(row.moduleCode())
                || !checked.getTargetType().equals(row.targetType())
                || !Integer.valueOf(checked.getCrossTenant()).equals(row.crossTenant())
                || !Objects.equals(checked.getSourceTenantCode(), row.sourceTenantCode())
                || !Objects.equals(checked.isPlatformActor() ? "PLATFORM_USER" : "USER", row.actorKind())
                || (checked.isPlatformActor() && (row.operatorUserId() == null
                    || row.operatorUserId().longValue() != checked.getPlatformActor().userId()))) {
                throw new IllegalArgumentException("模块13审计行与封闭追加scope不一致");
            }
            String kind = checked.getActionKind();
            if (kind.startsWith("DENIED_")) {
                if (!"权限拒绝".equals(row.actionType()) || checked.isPlatformActor()
                    || checked.getBeforeSnapshot().isBlank() || checked.getAfterSnapshot().isBlank()) {
                    throw new IllegalArgumentException("权限拒绝审计行与固定拒审scope不一致");
                }
                if (Integer.valueOf(1).equals(row.crossTenant())) {
                    if (row.sourceTenantCode() == null
                        || !row.sourceTenantCode().equals(checked.getActorHomeTenantCode())) {
                        throw new IllegalArgumentException("跨企业拒审来源必须是当前真实home");
                    }
                } else if (!Integer.valueOf(0).equals(row.crossTenant()) || row.sourceTenantCode() != null) {
                    throw new IllegalArgumentException("普通拒审来源字段无效");
                }
                if ("DENIED_C13".equals(kind) && (!"13".equals(row.moduleCode())
                    || !"跨企业授权".equals(row.targetType())
                    || !"cross:manage/cross:assign".equals(row.targetCode()))) {
                    throw new IllegalArgumentException("模块13详情拒审审计映射无效");
                }
            } else if ("SWITCH".equals(kind)) {
                if (!Integer.valueOf(1).equals(row.crossTenant()) || row.sourceTenantCode() == null
                    || !row.sourceTenantCode().equals(checked.getActorHomeTenantCode()) || checked.isPlatformActor()) {
                    throw new IllegalArgumentException("模块13切换审计主体与来源不一致");
                }
            } else if (kind.startsWith("LIFECYCLE_")) {
                if (!checked.isPlatformActor() || !Integer.valueOf(0).equals(row.crossTenant())
                    || row.sourceTenantCode() != null) {
                    throw new IllegalArgumentException("模块13生命周期审计主体或来源不一致");
                }
            } else {
                if (!row.targetCode().matches("[1-9][0-9]*")) {
                    throw new IllegalArgumentException("模块13关系审计目标ID无效");
                }
                if (!Integer.valueOf(0).equals(row.crossTenant()) || row.sourceTenantCode() != null
                    || checked.isPlatformActor()) {
                    throw new IllegalArgumentException("模块13普通关系审计主体或来源不一致");
                }
            }
            return checked;
        }

        public static TenantTableRouteService.ManagementAuditAppendScope requireManagementSuccess(
            TenantTableRouteService.ManagementAuditAppendScope scope, TenantAuditEventRow row) {
            TenantTableRouteService.ManagementAuditAppendScope checked = requireManagementScope(scope);
            checked.requireFrozenAuditRow(row);
            boolean tenantAdminReset = row != null
                && "TENANT_ADMIN_PASSWORD_RESET".equals(row.actionType())
                && "TENANT_ADMIN".equals(row.targetType())
                && checked.getUserAction() == TenantTableRouteService.UserManageAction.TENANT_ADMIN_RESET_PASSWORD
                && checked.getRoleAction() == null && checked.isPlatformActor()
                && checked.getFixedTargetUserId() != null
                && Long.toString(checked.getFixedTargetUserId()).equals(row.targetCode());
            TenantTableRouteService.UserManageAction expectedUserAction = row == null || row.actionType() == null ? null
                : switch (row.actionType()) {
                    case "USER_CREATE" -> TenantTableRouteService.UserManageAction.CREATE;
                    case "USER_UPDATE" -> TenantTableRouteService.UserManageAction.EDIT;
                    case "USER_STATUS_CHANGE" -> TenantTableRouteService.UserManageAction.STATUS;
                    case "USER_DELETE" -> TenantTableRouteService.UserManageAction.DELETE;
                    case "USER_RESET_PASSWORD" -> TenantTableRouteService.UserManageAction.RESET_PASSWORD;
                    default -> null;
                };
            TenantTableRouteService.RoleManageAction expectedRoleAction = row == null || row.actionType() == null ? null
                : switch (row.actionType()) {
                    case "ROLE_CREATE" -> TenantTableRouteService.RoleManageAction.CREATE;
                    case "ROLE_UPDATE" -> TenantTableRouteService.RoleManageAction.UPDATE;
                    case "ROLE_DELETE" -> TenantTableRouteService.RoleManageAction.DELETE;
                    default -> null;
                };
            boolean ordinaryUserAction = row != null && "USER".equals(row.targetType())
                && expectedUserAction != null && expectedUserAction == checked.getUserAction();
            boolean ordinaryRoleAction = row != null && "ROLE".equals(row.targetType())
                && expectedRoleAction != null && expectedRoleAction == checked.getRoleAction();
            boolean userExportAction = row != null && "USER_EXPORT".equals(row.targetType())
                && checked.getUserAction() == TenantTableRouteService.UserManageAction.EXPORT
                && checked.getRoleAction() == null && !checked.isPlatformActor()
                && ("USER_EXPORT_PUBLISH".equals(row.actionType()) || "USER_EXPORT_DOWNLOAD".equals(row.actionType()));
            boolean ordinaryManagementAction = ordinaryUserAction || ordinaryRoleAction;
            if (row == null || !Objects.equals(checked.getTenantCode(), row.tenantCode())
                || !Objects.equals(checked.getOperatorUserId(), row.operatorUserId())
                || !Objects.equals(checked.isPlatformActor() ? "PLATFORM_USER" : "USER", row.actorKind())
                || !"user_permission".equals(row.moduleCode())
                || !Integer.valueOf(0).equals(row.crossTenant()) || row.sourceTenantCode() != null
                || !(ordinaryManagementAction || tenantAdminReset || userExportAction)) {
                throw new IllegalArgumentException("身份管理审计行与固定追加scope不一致");
            }
            return checked;
        }

        public static TenantTableRouteService.FailureAuditAppendScope requireFailureScope(
            TenantTableRouteService.FailureAuditAppendScope scope, TenantAuditEventRow row) {
            if (scope == null || row == null) throw new IllegalArgumentException("失败审计scope与行不能为空");
            TenantTableRouteService.FailureAuditAppendScope checked =
                TenantTableRouteService.FailureAuditAppendScope.requireForSql(scope);
            if (checked.getAuditEventTable() == null || checked.getAuditEventTable().isBlank()) {
                throw new IllegalStateException("失败审计固定表不可用");
            }
            requireOrdinaryHomeRow(checked.getTenantCode(), row);
            return checked;
        }

        private static void requireOrdinaryHomeRow(String tenantCode, TenantAuditEventRow row) {
            if (row == null || tenantCode == null || !tenantCode.equals(row.tenantCode())
                || !"USER".equals(row.actorKind()) || !Integer.valueOf(0).equals(row.crossTenant())
                || row.sourceTenantCode() != null) {
                throw new IllegalArgumentException("普通企业审计行与固定追加scope不一致");
            }
        }
    }
}
