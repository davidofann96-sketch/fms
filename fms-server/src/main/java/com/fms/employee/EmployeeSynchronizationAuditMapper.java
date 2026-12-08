package com.fms.employee;

import java.math.BigInteger;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 普通员工同步的固定审计编号、企业锚与追加。 */
@Mapper
interface EmployeeSynchronizationAuditMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedAccess\" value=\"@com.fms.employee.EmployeeSynchronizationAuditMapper$Guard@requireAccess(result,subject)\"/>"
        + " SELECT UUID_SHORT()</script>")
    BigInteger allocateId(@Param("result") EmployeeSynchronizationWriter.Result result,
        @Param("subject") EmployeeAuditSubjectService.Subject subject);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedAccess\" value=\"@com.fms.employee.EmployeeSynchronizationAuditMapper$Guard@requireIdentityAccess(command)\"/>"
        + " SELECT guard_id FROM `${checkedAccess.auditIdentityGuardTable}` ORDER BY guard_id FOR UPDATE</script>")
    List<Integer> lockIdentity(@Param("command") EmployeeSynchronizationAuditWriter.Command command);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("<script><bind name=\"checkedAccess\" value=\"@com.fms.employee.EmployeeSynchronizationAuditMapper$Guard@requireCommandAccess(command)\"/>"
        + " INSERT INTO `${checkedAccess.auditAppendTable}` (event_id,event_schema_version,tenant_code,tenant_name,actor_kind,operator_user_id,operator_username,operator_real_name,client_ip,module_code,action_type,target_type,target_code,change_summary,before_snapshot,after_snapshot,cross_tenant,source_tenant_code,occurred_at_iso)"
        + " VALUES (#{command.row.eventId,jdbcType=BIGINT},1,#{command.row.tenantCode,jdbcType=VARCHAR},#{command.row.tenantName,jdbcType=VARCHAR},#{command.row.actorKind,jdbcType=VARCHAR},#{command.row.operatorUserId,jdbcType=BIGINT},#{command.row.operatorUsername,jdbcType=VARCHAR},#{command.row.operatorRealName,jdbcType=VARCHAR},#{command.row.clientIp,jdbcType=VARCHAR},#{command.row.moduleCode,jdbcType=VARCHAR},#{command.row.actionType,jdbcType=VARCHAR},#{command.row.targetType,jdbcType=VARCHAR},#{command.row.targetCode,jdbcType=VARCHAR},#{command.row.changeSummary,jdbcType=VARCHAR},#{command.row.beforeSnapshot,jdbcType=VARCHAR},#{command.row.afterSnapshot,jdbcType=VARCHAR},#{command.row.crossTenant,jdbcType=TINYINT},#{command.row.sourceTenantCode,jdbcType=VARCHAR},#{command.row.occurredAtIso,jdbcType=VARCHAR})</script>")
    int append(@Param("command") EmployeeSynchronizationAuditWriter.Command command);

    final class Guard {
        private Guard() {}
        public static EmployeeSynchronizationAccessService.Access requireAccess(EmployeeSynchronizationWriter.Result result,
            EmployeeAuditSubjectService.Subject subject) {
            if (result == null || subject == null) throw new IllegalArgumentException("原同步结果与审计主体不能为空");
            return subject.requireAuditAccess(result);
        }
        public static EmployeeSynchronizationAccessService.Access requireIdentityAccess(EmployeeSynchronizationAuditWriter.Command command) {
            if (command == null) throw new IllegalArgumentException("封闭审计命令不能为空");
            var access = command.requireAuditAccess();
            access.claimAuditIdentity(command);
            return access;
        }
        public static EmployeeSynchronizationAccessService.Access requireCommandAccess(EmployeeSynchronizationAuditWriter.Command command) {
            if (command == null) throw new IllegalArgumentException("封闭审计命令不能为空");
            var access = command.requireAuditAccess();
            access.claimAuditAppend(command);
            return access;
        }
    }
}

