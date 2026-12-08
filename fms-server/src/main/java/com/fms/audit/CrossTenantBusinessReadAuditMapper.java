package com.fms.audit;

import com.fms.audit.CrossTenantBusinessReadAuditService.Command;
import com.fms.audit.CrossTenantBusinessReadAuditService.Proof;
import java.math.BigInteger;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 跨企业业务查看的固定审计追加；目标表只从服务私有证明取得。 */
@Mapper
interface CrossTenantBusinessReadAuditMapper {
    String SOURCE_COMPARISON_SCOPE = """
        <script>
        <bind name="checked" value="@com.fms.audit.CrossTenantBusinessReadAuditMapper$Guard@requireComparison(command)"/>
        """;

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedProof\" value=\"@com.fms.audit.CrossTenantBusinessReadAuditMapper$Guard@requireAllocation(proof)\"/> SELECT UUID_SHORT()</script>")
    BigInteger allocateId(@Param("proof") Proof proof);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script><bind name=\"checkedProof\" value=\"@com.fms.audit.CrossTenantBusinessReadAuditMapper$Guard@requireLock(proof)\"/>"
        + " SELECT guard_id FROM `${checkedProof.auditIdentityGuardTable}` ORDER BY guard_id FOR UPDATE</script>")
    List<Integer> lockIdentity(@Param("proof") Proof proof);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(SOURCE_COMPARISON_SCOPE + "<bind name=\"eventTable\" value=\"checked.comparisonEventTable\"/>"
        + TenantAuditSourceComparison.ONLINE_SQL + "</script>")
    List<TenantAuditEventRow.StoredEvent> findSourceCandidates(@Param("command") Command command,
        @Param("afterEventId") Long afterEventId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("<script><bind name=\"checkedProof\" value=\"@com.fms.audit.CrossTenantBusinessReadAuditMapper$Guard@requireCommandAccess(command)\"/>"
        + " <bind name=\"source\" value=\"command.sourceColumns\"/>"
        + " INSERT INTO `${checkedProof.auditAppendTable}` (event_id,event_schema_version,tenant_code,tenant_name,actor_kind,operator_user_id,operator_username,operator_real_name,client_ip,module_code,action_type,target_type,target_code,change_summary,before_snapshot,after_snapshot,cross_tenant,source_tenant_code,occurred_at_iso,source_namespace,source_event_key,source_subevent_present,source_subevent_key,source_identity_hash)"
        + " VALUES (#{command.row.eventId,jdbcType=BIGINT},1,#{command.row.tenantCode,jdbcType=VARCHAR},#{command.row.tenantName,jdbcType=VARCHAR},#{command.row.actorKind,jdbcType=VARCHAR},#{command.row.operatorUserId,jdbcType=BIGINT},#{command.row.operatorUsername,jdbcType=VARCHAR},#{command.row.operatorRealName,jdbcType=VARCHAR},#{command.row.clientIp,jdbcType=VARCHAR},#{command.row.moduleCode,jdbcType=VARCHAR},#{command.row.actionType,jdbcType=VARCHAR},#{command.row.targetType,jdbcType=VARCHAR},#{command.row.targetCode,jdbcType=VARCHAR},#{command.row.changeSummary,jdbcType=VARCHAR},#{command.row.beforeSnapshot,jdbcType=VARCHAR},#{command.row.afterSnapshot,jdbcType=VARCHAR},#{command.row.crossTenant,jdbcType=TINYINT},#{command.row.sourceTenantCode,jdbcType=VARCHAR},#{command.row.occurredAtIso,jdbcType=VARCHAR},"
        + " #{source.namespace,jdbcType=VARBINARY},#{source.eventKey,jdbcType=LONGVARBINARY},#{source.subeventPresent,jdbcType=TINYINT},#{source.subeventKey,jdbcType=LONGVARBINARY},#{source.identityHash,jdbcType=BINARY})</script>")
    int append(@Param("command") Command command);

    final class Guard {
        private Guard() {}

        public static Proof requireAllocation(Proof proof) {
            if (proof == null) throw new IllegalArgumentException("跨企业读取审计证明不能为空");
            return proof.claimAllocation();
        }

        public static Proof requireLock(Proof proof) {
            if (proof == null) throw new IllegalArgumentException("跨企业读取审计证明不能为空");
            return proof.claimLock();
        }

        public static Command requireComparison(Command command) {
            if (command == null) throw new IllegalArgumentException("跨企业凭证审计命令不能为空");
            return command.requireComparison();
        }

        public static Proof requireCommandAccess(Command command) {
            if (command == null || command.getRow() == null) {
                throw new IllegalArgumentException("跨企业读取审计命令不能为空");
            }
            return command.requireAuditAccess().claimAppend(command.getRow());
        }
    }
}
