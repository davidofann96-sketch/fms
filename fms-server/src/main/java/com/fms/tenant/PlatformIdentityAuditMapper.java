package com.fms.tenant;

import java.math.BigInteger;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 平台身份公共审计固定写入；各方法只开放其签名事件类型。 */
@Mapper
interface PlatformIdentityAuditMapper {
    String RECOVERY_SOURCE_COMPARISON_SCOPE = """
        <script>
        <bind name="checked" value="@com.fms.auth.AuthService$IdentityLoginAuditAppendScope@requireForRecoveryComparison(scope)"/>
        <bind name="source" value="checked.sourceColumns"/>
        """;

    record RecoveryCandidate(Long eventId, String actorKind, Long operatorUserId, byte[] operatorUsername,
        String operatorRealName, Long subjectUserId, byte[] subjectUsername, byte[] attemptedUsername,
        String clientIp, String moduleCode, String actionType, String targetType, byte[] targetCode,
        String changeSummary, String beforeState, String afterState, String occurredAtIso, LocalDateTime createTime,
        byte[] sourceNamespace, byte[] sourceEventKey, Integer sourceSubeventPresent, byte[] sourceSubeventKey,
        byte[] sourceIdentityHash) {
        @Override public String toString() { return "RecoveryCandidate[身份事实已隐藏]"; }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.auth.AuthService$IdentityLoginAuditAppendScope@requireForIdentityLock(scope)\"/>"
        + " SELECT guard_id FROM platform_audit_identity_guard ORDER BY guard_id FOR UPDATE</script>")
    java.util.List<Integer> lockLoginIdentity(
        @Param("scope") com.fms.auth.AuthService.IdentityLoginAuditAppendScope scope);

    String EVENT_COLUMNS = """
               event_id AS eventId,actor_kind AS actorKind,operator_user_id AS operatorUserId,
               operator_username AS operatorUsername,operator_real_name AS operatorRealName,
               subject_user_id AS subjectUserId,subject_username AS subjectUsername,
               attempted_username AS attemptedUsername,client_ip AS clientIp,module_code AS moduleCode,
               action_type AS actionType,target_type AS targetType,target_code AS targetCode,change_summary AS changeSummary,
               CAST(before_state AS CHAR) AS beforeState,CAST(after_state AS CHAR) AS afterState,occurred_at_iso AS occurredAtIso,
               create_time AS createTime,source_namespace AS sourceNamespace,source_event_key AS sourceEventKey,
               source_subevent_present AS sourceSubeventPresent,source_subevent_key AS sourceSubeventKey,
               source_identity_hash AS sourceIdentityHash
        """;

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(RECOVERY_SOURCE_COMPARISON_SCOPE + " SELECT " + EVENT_COLUMNS + """
        FROM platform_identity_audit WHERE source_identity_hash=#{source.identityHash,jdbcType=BINARY}
        """ + PlatformTenantBusinessAuditMapper.ONLINE_CANDIDATES_TAIL + "</script>")
    List<RecoveryCandidate> findRecoveryCandidates(
        @Param("scope") com.fms.auth.AuthService.IdentityLoginAuditAppendScope scope,
        @Param("afterEventId") Long afterEventId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.TenantTableRouteService$PlatformPermissionDeniedAuditAppendScope@requireForIdentityLock(scope)\"/>"
        + " SELECT guard_id FROM platform_audit_identity_guard ORDER BY guard_id FOR UPDATE</script>")
    java.util.List<Integer> lockPermissionDeniedIdentity(
        @Param("scope") TenantTableRouteService.PlatformPermissionDeniedAuditAppendScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"scope\" value=\"@com.fms.tenant.TenantService$TenantCreationFailureAuditAppendScope@requireForAllocation(scope)\"/> SELECT UUID_SHORT()</script>")
    BigInteger allocateTenantCreationFailureId(
        @Param("scope") TenantService.TenantCreationFailureAuditAppendScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.TenantService$TenantCreationFailureAuditAppendScope@requireForIdentityLock(scope)\"/>"
        + " SELECT guard_id FROM platform_audit_identity_guard ORDER BY guard_id FOR UPDATE</script>")
    java.util.List<Integer> lockTenantCreationFailureIdentity(
        @Param("scope") TenantService.TenantCreationFailureAuditAppendScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("<script><bind name=\"scope\" value=\"@com.fms.tenant.TenantService$TenantCreationFailureAuditAppendScope@requireForInsert(scope,row)\"/>"
        + " INSERT INTO platform_identity_audit"
        + " (event_id,actor_kind,operator_user_id,operator_username,operator_real_name,subject_user_id,subject_username,client_ip,module_code,action_type,target_type,target_code,change_summary,before_state,after_state,occurred_at_iso)"
        + " VALUES (#{row.eventId,jdbcType=BIGINT},'PLATFORM_USER',#{row.operatorUserId,jdbcType=BIGINT},#{row.operatorUsername,jdbcType=VARBINARY},#{row.operatorRealName,jdbcType=LONGVARCHAR},NULL,NULL,#{row.clientIp,jdbcType=VARCHAR},'tenant','TENANT_CREATE_FAILURE',#{row.targetType,jdbcType=VARCHAR},#{row.targetCode,jdbcType=VARBINARY},#{row.changeSummary,jdbcType=VARCHAR},CAST('{}' AS JSON),CAST('{}' AS JSON),#{row.occurredAtIso,jdbcType=VARCHAR})</script>")
    int appendTenantCreationFailure(
        @Param("scope") TenantService.TenantCreationFailureAuditAppendScope scope,
        @Param("row") TenantCreationFailureAuditRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checked\" value=\"@com.fms.tenant.PlatformIdentityAuditMapper$Guard@requirePermissionDeniedScope(scope)\"/>"
        + " SELECT UUID_SHORT()</script>")
    BigInteger allocatePermissionDeniedId(
        @Param("scope") TenantTableRouteService.PlatformPermissionDeniedAuditAppendScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.PlatformIdentityAuditMapper$Guard@requirePermissionDeniedRow(scope,row)"/>
        INSERT INTO platform_identity_audit
          (event_id,actor_kind,operator_user_id,operator_username,operator_real_name,
           subject_user_id,subject_username,attempted_username,client_ip,module_code,action_type,
           target_type,target_code,change_summary,before_state,after_state,occurred_at_iso)
        VALUES
          (#{row.eventId,jdbcType=BIGINT},'PLATFORM_USER',#{row.operatorUserId,jdbcType=BIGINT},
           #{row.operatorUsername,jdbcType=VARBINARY},#{row.operatorRealName,jdbcType=LONGVARCHAR},
           NULL,NULL,NULL,#{row.clientIp,jdbcType=VARCHAR},#{row.moduleCode,jdbcType=VARCHAR},
           '权限拒绝',#{row.targetType,jdbcType=VARCHAR},#{row.targetCode,jdbcType=VARBINARY},
           #{row.changeSummary,jdbcType=VARCHAR},CAST(#{row.beforeState,jdbcType=LONGVARCHAR} AS JSON),
           CAST(#{row.afterState,jdbcType=LONGVARCHAR} AS JSON),#{row.occurredAtIso,jdbcType=VARCHAR})
        </script>
        """)
    int appendPermissionDenied(
        @Param("scope") TenantTableRouteService.PlatformPermissionDeniedAuditAppendScope scope,
        @Param("row") PlatformIdentityLoginAuditWriter.PlatformPermissionDeniedAuditRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"scope\" value=\"@com.fms.auth.AuthService$IdentityLoginAuditAppendScope@requireForUnknownAllocation(scope)\"/> SELECT UUID_SHORT()</script>")
    BigInteger allocateUnknownLoginId(
        @Param("scope") com.fms.auth.AuthService.IdentityLoginAuditAppendScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"scope\" value=\"@com.fms.auth.AuthService$IdentityLoginAuditAppendScope@requireForKnownAllocation(scope)\"/> SELECT UUID_SHORT()</script>")
    BigInteger allocateKnownLoginId(
        @Param("scope") com.fms.auth.AuthService.IdentityLoginAuditAppendScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedScope" value="@com.fms.auth.AuthService$IdentityLoginAuditAppendScope@requireForUnknownInsert(scope,eventId)"/>
        INSERT INTO platform_identity_audit
          (event_id,actor_kind,operator_user_id,operator_username,operator_real_name,
           subject_user_id,subject_username,attempted_username,client_ip,module_code,action_type,
           target_type,target_code,change_summary,before_state,after_state,occurred_at_iso)
        VALUES
          (#{eventId,jdbcType=BIGINT},'AUTHENTICATION_ATTEMPT',NULL,NULL,NULL,NULL,NULL,
           #{checkedScope.attemptedUsername,jdbcType=VARBINARY},
           #{checkedScope.clientIp,jdbcType=VARCHAR},'auth','AUTH_LOGIN_FAILURE',
           #{checkedScope.targetType,jdbcType=VARCHAR},#{checkedScope.targetCode,jdbcType=VARBINARY},
           '未知账号登录失败',CAST('{}' AS JSON),CAST('{}' AS JSON),
           #{checkedScope.occurredAtIso,jdbcType=VARCHAR})
        </script>
        """)
    int appendUnknownLogin(
        @Param("scope") com.fms.auth.AuthService.IdentityLoginAuditAppendScope scope,
        @Param("eventId") long eventId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedScope" value="@com.fms.auth.AuthService$IdentityLoginAuditAppendScope@requireForKnownInsert(scope,eventId)"/>
        <bind name="source" value="checkedScope.sourceColumns"/>
        INSERT INTO platform_identity_audit
          (event_id,actor_kind,operator_user_id,operator_username,operator_real_name,
           subject_user_id,subject_username,attempted_username,client_ip,module_code,action_type,
           target_type,target_code,change_summary,before_state,after_state,occurred_at_iso,
           source_namespace,source_event_key,source_subevent_present,source_subevent_key,source_identity_hash)
        VALUES
          (#{eventId,jdbcType=BIGINT},#{checkedScope.actorKind,jdbcType=VARCHAR},
           #{checkedScope.operatorUserId,jdbcType=BIGINT},#{checkedScope.operatorUsername,jdbcType=VARBINARY},
           #{checkedScope.operatorRealName,jdbcType=LONGVARCHAR},#{checkedScope.subjectUserId,jdbcType=BIGINT},
           #{checkedScope.subjectUsername,jdbcType=VARBINARY},NULL,#{checkedScope.clientIp,jdbcType=VARCHAR},
           'auth',#{checkedScope.actionType,jdbcType=VARCHAR},#{checkedScope.targetType,jdbcType=VARCHAR},
           #{checkedScope.targetCode,jdbcType=VARBINARY},#{checkedScope.changeSummary,jdbcType=VARCHAR},
           CAST(#{checkedScope.beforeState,jdbcType=LONGVARCHAR} AS JSON),
           CAST(#{checkedScope.afterState,jdbcType=LONGVARCHAR} AS JSON),
           #{checkedScope.occurredAtIso,jdbcType=VARCHAR},
           #{source.namespace,jdbcType=VARBINARY},#{source.eventKey,jdbcType=LONGVARBINARY},
           #{source.subeventPresent,jdbcType=TINYINT},#{source.subeventKey,jdbcType=LONGVARBINARY},
           #{source.identityHash,jdbcType=BINARY})
        </script>
        """)
    int appendKnownLogin(
        @Param("scope") com.fms.auth.AuthService.IdentityLoginAuditAppendScope scope,
        @Param("eventId") long eventId);

    final class Guard {
        private Guard() { }

        public static TenantTableRouteService.PlatformPermissionDeniedAuditAppendScope requirePermissionDeniedScope(
            TenantTableRouteService.PlatformPermissionDeniedAuditAppendScope scope) {
            if (scope == null) throw new IllegalArgumentException("平台权限拒绝审计能力不能为空");
            return TenantTableRouteService.PlatformPermissionDeniedAuditAppendScope.requireForAllocation(scope);
        }

        public static TenantTableRouteService.PlatformPermissionDeniedAuditAppendScope requirePermissionDeniedRow(
            TenantTableRouteService.PlatformPermissionDeniedAuditAppendScope scope,
            PlatformIdentityLoginAuditWriter.PlatformPermissionDeniedAuditRow row) {
            if (scope == null) throw new IllegalArgumentException("平台权限拒绝审计能力不能为空");
            TenantTableRouteService.PlatformPermissionDeniedAuditAppendScope checked =
                TenantTableRouteService.PlatformPermissionDeniedAuditAppendScope.requireForInsert(scope);
            if (row == null || row.eventId() <= 0 || row.operatorUserId() != checked.getOperatorUserId()
                || !row.operatorUsername().equals(checked.getOperatorUsername())
                || !java.util.Objects.equals(row.operatorRealName(), checked.getOperatorRealName())
                || !row.clientIp().equals(checked.getClientIp()) || !row.moduleCode().equals(checked.getModuleCode())
                || !row.actionType().equals(checked.getActionType())
                || !row.targetType().equals(checked.getTargetType()) || !row.targetCode().equals(checked.getTargetCode())
                || !row.changeSummary().equals(checked.getChangeSummary())
                || !row.beforeState().equals(checked.getBeforeState()) || !row.afterState().equals(checked.getAfterState())
                || !validPermissionDeniedMapping(row.moduleCode(), row.targetType(), row.targetCode())) {
                throw new IllegalArgumentException("平台权限拒绝审计行与固定公共scope不一致");
            }
            return checked;
        }

        private static boolean validPermissionDeniedMapping(String module, String targetType, String targetCode) {
            return ("01".equals(module) && "企业管理".equals(targetType))
                || ("02".equals(module) && "权限点".equals(targetType))
                || ("04".equals(module) && "科目版本".equals(targetType))
                || ("13".equals(module) && "跨企业授权".equals(targetType)
                    && "cross:manage/cross:assign".equals(targetCode));
        }
    }
}
