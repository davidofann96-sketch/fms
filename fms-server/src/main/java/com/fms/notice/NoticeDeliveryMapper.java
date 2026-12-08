package com.fms.notice;

import com.fms.tenant.TenantTableRouteService.NoticeInternalWriteScope;
import com.fms.tenant.TenantTableRouteService.NoticeSqlOperation;
import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 固定通知恢复SQL；企业表名和目录分页来自本次可信任务范围。 */
@Mapper
public interface NoticeDeliveryMapper {
    int MAX_DELIVERY_ATTEMPTS = 5;
    String RETRY_DUE_AT_SQL = " DATE_ADD(UTC_TIMESTAMP(6),INTERVAL LEAST(1800,30*POW(2,task.attempt_no-1)) SECOND) ";
    String CURRENT_PERMIT_MATCH = """
        task.state IN ('IN_FLIGHT','UNKNOWN')
        AND task.current_attempt_id=attempt.attempt_id AND task.fence=attempt.fence
        AND task.receipt_id=#{claim.task.receiptId} AND task.attempt_no=attempt.attempt_no
        AND BINARY task.application_ref=BINARY attempt.application_ref AND task.application_revision=attempt.application_revision
        AND task.source_identity_epoch=attempt.source_identity_epoch AND task.target_binding_ref=attempt.target_binding_ref
        AND task.binding_revision=attempt.binding_revision AND task.payload_revision=attempt.payload_revision
        AND task.payload_digest=attempt.payload_digest
        """;

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "id", javaType = Long.class, id = true),
        @Arg(column = "tenant_code", javaType = String.class),
        @Arg(column = "status", javaType = String.class)
    })
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.notice.NoticeDeliveryRecoveryService$DirectoryScope@requireForSql(scope)"/>
        SELECT id, tenant_code, status FROM tenant
        WHERE id &gt; #{checked.afterId} ORDER BY id LIMIT 100
        </script>
        """)
    List<TenantCandidate> nextTenantsSql(@Param("scope") NoticeDeliveryRecoveryService.DirectoryScope scope);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.notice.NoticeDeliveryRecoveryService$DirectoryScope@requireForSql(scope)"/>
        SELECT DISTINCT receipt.recipient_user_id FROM platform_identity_notice_channel_task task
        JOIN platform_identity_notice_recipient_receipt receipt ON receipt.receipt_id=task.receipt_id
        WHERE receipt.recipient_user_id &gt; #{checked.afterId} AND task.state IN ('CLAIMED','IN_FLIGHT')
          AND (task.lease_until IS NULL OR task.lease_until &lt;= UTC_TIMESTAMP(6))
        ORDER BY receipt.recipient_user_id LIMIT 100
        </script>
        """)
    List<Long> nextPlatformIdentitiesSql(@Param("scope") NoticeDeliveryRecoveryService.DirectoryScope scope);

    default DeliveryMetrics metrics(NoticeInternalWriteScope scope) {
        return scope.executeSql(NoticeSqlOperation.DELIVERY_METRICS,() -> metricsSql(scope));
    }

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column="backlog_count",javaType=Long.class),@Arg(column="backlog_since",javaType=java.time.LocalDateTime.class),
        @Arg(column="unknown_count",javaType=Long.class),@Arg(column="unknown_since",javaType=java.time.LocalDateTime.class),
        @Arg(column="blocked_count",javaType=Long.class),@Arg(column="blocked_since",javaType=java.time.LocalDateTime.class),
        @Arg(column="no_recipient_count",javaType=Long.class),@Arg(column="no_recipient_since",javaType=java.time.LocalDateTime.class)})
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_METRICS)"/>
        SELECT
          (SELECT COUNT(*) FROM `${checked.noticeChannelTaskTable}` WHERE state IN ('PENDING','RETRY_WAIT','CLAIMED','IN_FLIGHT')) AS backlog_count,
          (SELECT MIN(due_at) FROM `${checked.noticeChannelTaskTable}` WHERE state IN ('PENDING','RETRY_WAIT','CLAIMED','IN_FLIGHT')) AS backlog_since,
          (SELECT COUNT(*) FROM `${checked.noticeChannelTaskTable}` WHERE state='UNKNOWN') AS unknown_count,
          (SELECT MIN(update_time) FROM `${checked.noticeChannelTaskTable}` WHERE state='UNKNOWN') AS unknown_since,
          (SELECT COUNT(*) FROM `${checked.noticeChannelTaskTable}` WHERE state='BLOCKED') AS blocked_count,
          (SELECT MIN(update_time) FROM `${checked.noticeChannelTaskTable}` WHERE state='BLOCKED') AS blocked_since,
          unassigned.no_recipient_count,unassigned.no_recipient_since
        FROM (SELECT COUNT(*) AS no_recipient_count,MIN(create_time) AS no_recipient_since
              FROM `${checked.noticeEventIntentTable}` WHERE reason_code='NO_ELIGIBLE_RECIPIENT') unassigned
        </script>
        """)
    DeliveryMetrics metricsSql(@Param("scope") NoticeInternalWriteScope scope);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column="backlog_count",javaType=Long.class),@Arg(column="backlog_since",javaType=java.time.LocalDateTime.class),
        @Arg(column="unknown_count",javaType=Long.class),@Arg(column="unknown_since",javaType=java.time.LocalDateTime.class),
        @Arg(column="blocked_count",javaType=Long.class),@Arg(column="blocked_since",javaType=java.time.LocalDateTime.class),
        @Arg(column="no_recipient_count",javaType=Long.class),@Arg(column="no_recipient_since",javaType=java.time.LocalDateTime.class)})
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.notice.NoticeDeliveryRecoveryService$DirectoryScope@requireForSql(scope)"/>
        SELECT
          (SELECT COUNT(*) FROM platform_identity_notice_channel_task WHERE state IN ('PENDING','RETRY_WAIT','CLAIMED','IN_FLIGHT')) AS backlog_count,
          (SELECT MIN(due_at) FROM platform_identity_notice_channel_task WHERE state IN ('PENDING','RETRY_WAIT','CLAIMED','IN_FLIGHT')) AS backlog_since,
          (SELECT COUNT(*) FROM platform_identity_notice_channel_task WHERE state='UNKNOWN') AS unknown_count,
          (SELECT MIN(update_time) FROM platform_identity_notice_channel_task WHERE state='UNKNOWN') AS unknown_since,
          (SELECT COUNT(*) FROM platform_identity_notice_channel_task WHERE state='BLOCKED') AS blocked_count,
          (SELECT MIN(update_time) FROM platform_identity_notice_channel_task WHERE state='BLOCKED') AS blocked_since,
          unassigned.no_recipient_count,unassigned.no_recipient_since
        FROM (SELECT COUNT(*) AS no_recipient_count,MIN(create_time) AS no_recipient_since
              FROM platform_identity_notice_event_intent WHERE reason_code='NO_ELIGIBLE_RECIPIENT') unassigned
        </script>
        """)
    DeliveryMetrics platformMetricsSql(@Param("scope") NoticeDeliveryRecoveryService.DirectoryScope scope);

    record DeliveryMetrics(Long backlogCount,java.time.LocalDateTime backlogSince,Long unknownCount,java.time.LocalDateTime unknownSince,
        Long blockedCount,java.time.LocalDateTime blockedSince,Long noRecipientCount,java.time.LocalDateTime noRecipientSince) {}

    default List<ExpiredLease> expiredLeases(NoticeInternalWriteScope scope) {
        return scope.executeSql(NoticeSqlOperation.DELIVERY_RECOVERY_SELECT, () -> expiredLeasesSql(scope));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "task_id", javaType = Long.class, id = true),
        @Arg(column = "state", javaType = String.class),
        @Arg(column = "current_attempt_id", javaType = Long.class),
        @Arg(column = "fence", javaType = Long.class),
        @Arg(column = "revision", javaType = Long.class)
    })
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_RECOVERY_SELECT)"/>
        SELECT task.task_id,task.state,task.current_attempt_id,task.fence,task.revision
        FROM `${checked.noticeChannelTaskTable}` task
        <if test="checked.platformIdentity">
        JOIN `${checked.noticeRecipientReceiptTable}` receipt ON receipt.receipt_id=task.receipt_id
          AND receipt.recipient_user_id=#{checked.identityId}
        </if>
        WHERE task.state IN ('CLAIMED', 'IN_FLIGHT')
          AND (task.lease_until IS NULL OR task.lease_until &lt;= UTC_TIMESTAMP(6))
        ORDER BY task.lease_until,task.task_id LIMIT 100
        </script>
        """)
    List<ExpiredLease> expiredLeasesSql(@Param("scope") NoticeInternalWriteScope scope);

    default int recoverUnpermittedClaim(NoticeInternalWriteScope scope, ExpiredLease task) {
        return scope.executeSql(NoticeSqlOperation.DELIVERY_RECOVER_CLAIMED,
            () -> recoverUnpermittedClaimSql(scope, task));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_RECOVER_CLAIMED)"/>
        <bind name="maxAttempts" value="@com.fms.notice.NoticeDeliveryMapper@MAX_DELIVERY_ATTEMPTS"/>
        UPDATE `${checked.noticeChannelTaskTable}` task
        JOIN `${checked.noticeDeliveryAttemptTable}` attempt
          ON attempt.attempt_id=task.current_attempt_id AND attempt.task_id=task.task_id
         AND attempt.fence=task.fence AND attempt.attempt_no=task.attempt_no
         AND BINARY attempt.worker_ref=BINARY task.lease_owner
        <if test="checked.platformIdentity">
        JOIN `${checked.noticeRecipientReceiptTable}` receipt ON receipt.receipt_id=task.receipt_id
          AND receipt.recipient_user_id=#{checked.identityId}
        </if>
        SET task.state=CASE WHEN task.attempt_no &lt; #{maxAttempts} THEN 'RETRY_WAIT' ELSE 'FAILED' END,
            task.current_attempt_id=CASE WHEN task.attempt_no &lt; #{maxAttempts} THEN NULL ELSE task.current_attempt_id END,
            task.lease_owner=NULL, task.lease_until=NULL, task.revision=task.revision+1,
            task.due_at=CASE WHEN task.attempt_no &lt; #{maxAttempts} THEN """ + RETRY_DUE_AT_SQL + """
                ELSE task.due_at END,
            task.reason_code=CASE WHEN task.attempt_no &lt; #{maxAttempts}
                THEN 'LEASE_EXPIRED_BEFORE_PERMIT' ELSE 'RETRY_EXHAUSTED' END
        WHERE task.task_id=#{task.taskId} AND task.state='CLAIMED' AND task.fence=#{task.fence}
          AND task.revision=#{task.revision} AND task.current_attempt_id=#{task.currentAttemptId}
          AND task.lease_until &lt;= UTC_TIMESTAMP(6)
          AND task.attempt_no &gt; 0 AND attempt.revision=1
          AND attempt.send_permit IS NULL AND attempt.permitted_at IS NULL AND attempt.result_code IS NULL
        </script>
        """)
    int recoverUnpermittedClaimSql(@Param("scope") NoticeInternalWriteScope scope, @Param("task") ExpiredLease task);

    default int markUnknown(NoticeInternalWriteScope scope, ExpiredLease task, String reason) {
        return scope.executeSql(NoticeSqlOperation.DELIVERY_MARK_UNKNOWN, () -> markUnknownSql(scope, task, reason));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_MARK_UNKNOWN)"/>
        UPDATE `${checked.noticeChannelTaskTable}` task
        SET task.state='UNKNOWN',task.reason_code=#{reason},task.revision=task.revision+1
        WHERE task.task_id=#{task.taskId} AND task.state=#{task.state} AND task.fence=#{task.fence} AND task.revision=#{task.revision}
          AND task.current_attempt_id &lt;=&gt; #{task.currentAttemptId,jdbcType=BIGINT}
          AND (task.lease_until IS NULL OR task.lease_until &lt;= UTC_TIMESTAMP(6))
        <if test="checked.platformIdentity">
          AND EXISTS (SELECT 1 FROM `${checked.noticeRecipientReceiptTable}` receipt
            WHERE receipt.receipt_id=task.receipt_id AND receipt.recipient_user_id=#{checked.identityId})
        </if>
        </script>
        """)
    int markUnknownSql(@Param("scope") NoticeInternalWriteScope scope, @Param("task") ExpiredLease task,
        @Param("reason") String reason);

    default int recordRecovery(NoticeInternalWriteScope scope, ExpiredLease task, String result) {
        return scope.executeSql(NoticeSqlOperation.DELIVERY_RECORD_RECOVERY,
            () -> recordRecoverySql(scope, task, result));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_RECORD_RECOVERY)"/>
        UPDATE `${checked.noticeDeliveryAttemptTable}` attempt
        JOIN `${checked.noticeChannelTaskTable}` task ON task.task_id=attempt.task_id
        <if test="checked.platformIdentity">
        JOIN `${checked.noticeRecipientReceiptTable}` receipt ON receipt.receipt_id=task.receipt_id
          AND receipt.recipient_user_id=#{checked.identityId}
        </if>
        SET attempt.result_code=#{result},attempt.revision=attempt.revision+1,
            attempt.observations=JSON_ARRAY_APPEND(COALESCE(attempt.observations,JSON_ARRAY()),'$',
                JSON_OBJECT('worker','notice_delivery_recovery','result',#{result},'fence',#{task.fence}))
        WHERE attempt.attempt_id=#{task.currentAttemptId} AND attempt.task_id=#{task.taskId} AND attempt.fence=#{task.fence}
          AND attempt.revision &gt; 0 AND attempt.result_code IS NULL
          AND (attempt.observations IS NULL OR JSON_TYPE(attempt.observations)='ARRAY')
          AND ((#{result}='NOT_SENT_LEASE_EXPIRED' AND attempt.revision=1
                AND attempt.send_permit IS NULL AND attempt.permitted_at IS NULL)
            OR (#{result}='UNKNOWN' AND attempt.send_permit IS NOT NULL))
        </script>
        """)
    int recordRecoverySql(@Param("scope") NoticeInternalWriteScope scope, @Param("task") ExpiredLease task,
        @Param("result") String result);

    default List<PendingTask> claimCandidate(NoticeInternalWriteScope scope) {
        return scope.executeSql(NoticeSqlOperation.DELIVERY_CLAIM_SELECT, () -> claimCandidateSql(scope));
    }
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column="task_id",javaType=Long.class,id=true),@Arg(column="receipt_id",javaType=Long.class),
        @Arg(column="attempt_no",javaType=Integer.class),@Arg(column="fence",javaType=Long.class),
        @Arg(column="revision",javaType=Long.class),@Arg(column="recipient_user_id",javaType=Long.class),
        @Arg(column="event_key",javaType=String.class),@Arg(column="notice_type",javaType=String.class),
        @Arg(column="source_code",javaType=String.class),@Arg(column="source_object_ref",javaType=String.class),
        @Arg(column="initiator_kind",javaType=String.class),@Arg(column="initiator_id",javaType=Long.class),
        @Arg(column="result_revision",javaType=String.class),@Arg(column="source_proof_ref",javaType=String.class),
        @Arg(column="application_ref",javaType=byte[].class),@Arg(column="application_revision",javaType=Long.class),
        @Arg(column="source_identity_epoch",javaType=byte[].class),@Arg(column="target_binding_ref",javaType=byte[].class),
        @Arg(column="binding_revision",javaType=byte[].class),@Arg(column="payload_ref",javaType=String.class),
        @Arg(column="payload_summary",javaType=String.class),@Arg(column="payload_target",javaType=String.class),
        @Arg(column="payload_revision",javaType=Long.class),@Arg(column="payload_digest",javaType=byte[].class)})
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_CLAIM_SELECT)"/>
        SELECT task.task_id,task.receipt_id,task.attempt_no,task.fence,task.revision,receipt.recipient_user_id,
               receipt.event_key,receipt.notice_type,intent.source_code,intent.source_object_ref,intent.initiator_kind,
               intent.initiator_id,intent.result_revision,intent.source_proof_ref,task.application_ref,task.application_revision,
               task.source_identity_epoch,task.target_binding_ref,task.binding_revision,task.payload_ref,
               task.payload_summary,task.payload_target,task.payload_revision,task.payload_digest
        FROM `${checked.noticeChannelTaskTable}` task
        JOIN `${checked.noticeRecipientReceiptTable}` receipt ON receipt.receipt_id=task.receipt_id
        JOIN `${checked.noticeEventIntentTable}` intent ON intent.intent_id=receipt.intent_id
        WHERE task.channel='WECOM' AND task.state IN ('PENDING','RETRY_WAIT') AND task.due_at &lt;= UTC_TIMESTAMP(6)
          AND intent.state='PERSISTED' AND receipt.outcome='QUEUED'
          AND BINARY intent.notice_type=BINARY receipt.notice_type AND BINARY intent.event_key=BINARY receipt.event_key
          AND intent.owner_id=#{checked.tenantId}
          AND ((intent.source_code='PASSWORD_EXPIRATION' AND BINARY receipt.notice_type=BINARY 'PASSWORD_EXPIRING'
                  AND BINARY intent.source_object_ref=BINARY CAST(receipt.recipient_user_id AS CHAR))
               OR (intent.source_code='PERIOD_CLOSED' AND BINARY receipt.notice_type=BINARY 'CLOSING_COMPLETED')
               OR (BINARY intent.source_code=BINARY 'PERIOD_CLOSED' AND BINARY receipt.notice_type=BINARY 'AGED_ASSET_REMINDER')
               OR (intent.source_code='PERIOD_CLOSE_FAILED' AND BINARY receipt.notice_type=BINARY 'CLOSING_FAILED')
               OR (BINARY intent.source_code=BINARY 'TENANT_INITIALIZATION'
                   AND BINARY receipt.notice_type=BINARY 'TENANT_INITIALIZATION_COMPLETED')
               OR (BINARY intent.source_code=BINARY 'CLOSING_REMINDER' AND BINARY receipt.notice_type=BINARY 'CLOSING_REMINDER')
               OR (BINARY intent.source_code=BINARY 'DEPRECIATION_PENDING' AND BINARY receipt.notice_type=BINARY 'DEPRECIATION_PENDING')
               OR (intent.source_code='VOUCHER' AND BINARY receipt.notice_type=BINARY 'VOUCHER_REVIEW_RETURNED')
               OR (BINARY intent.source_code=BINARY 'VOUCHER' AND BINARY receipt.notice_type=BINARY 'VOUCHER_POSTED')
               OR (BINARY intent.source_code=BINARY 'VOUCHER' AND BINARY receipt.notice_type=BINARY 'VOUCHER_PENDING_REVIEW'
                   AND (BINARY intent.initiator_kind=BINARY 'USER' OR intent.source_proof_ref LIKE 'external-request-event:%'))
               OR (BINARY intent.source_code=BINARY 'CROSS_AUTHORIZATION'
                   AND BINARY receipt.notice_type IN (BINARY 'CROSS_AUTHORIZATION_REVOKED', BINARY 'CROSS_AUTHORIZATION_EXPIRED')))
        ORDER BY task.due_at,task.task_id LIMIT 1 FOR UPDATE
        </script>
        """)
    List<PendingTask> claimCandidateSql(@Param("scope") NoticeInternalWriteScope scope);

    default List<PeriodSource> lockPeriodSource(NoticeInternalWriteScope scope,NoticeDeliveryService.Claim claim) {
        claim.requireCandidateScope(scope);
        return scope.executeSql(NoticeSqlOperation.DELIVERY_PERIOD_SOURCE_SELECT,()->lockPeriodSourceSql(scope,claim));
    }
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column="result_state",javaType=String.class), @Arg(column="period_status",javaType=String.class),
        @Arg(column="aged_asset_present",javaType=Integer.class), @Arg(column="newer_close_exists",javaType=Integer.class)})
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_PERIOD_SOURCE_SELECT)"/>
        <bind name="validatedClaim" value="@com.fms.notice.NoticeDeliveryService$Claim@requirePeriodSource(claim, scope)"/>
        SELECT command.result_state, period.status AS period_status,
        <choose>
          <when test="validatedClaim.agedAssetReminder">
            CASE WHEN EXISTS (SELECT 1 FROM `${checked.deliveryAgedAssetTable}`
                WHERE status='IN_USE' AND fully_depreciated=1) THEN 1 ELSE 0 END
          </when>
          <otherwise>NULL</otherwise>
        </choose> AS aged_asset_present,
        CASE WHEN EXISTS (SELECT 1 FROM `${checked.noticeEventIntentTable}` newer
            JOIN `${checked.periodCloseCommandTable}` later_command ON later_command.command_id=UNHEX(newer.source_proof_ref)
            WHERE newer.intent_id &gt; intent.intent_id AND newer.owner_id=intent.owner_id
              AND BINARY newer.notice_type=BINARY 'CLOSING_COMPLETED' AND BINARY newer.source_code=BINARY 'PERIOD_CLOSED'
              AND BINARY newer.state=BINARY 'PERSISTED' AND BINARY newer.source_object_ref=BINARY command.period_id
              AND later_command.command_id != command.command_id
              AND later_command.period_id=command.period_id AND later_command.period_year=command.period_year
              AND later_command.period_month=command.period_month AND later_command.revision=2
              AND BINARY later_command.result_state=BINARY 'SUCCEEDED' AND later_command.completed_at IS NOT NULL)
          THEN 1 ELSE 0 END AS newer_close_exists
        FROM `${checked.periodCloseCommandTable}` command
        JOIN `${checked.accountingPeriodTable}` period ON period.id=command.period_id
        JOIN `${checked.noticeRecipientReceiptTable}` receipt ON receipt.receipt_id=#{validatedClaim.task.receiptId}
          AND receipt.recipient_user_id=#{validatedClaim.task.recipientUserId} AND receipt.outcome='QUEUED'
        JOIN `${checked.noticeEventIntentTable}` intent ON intent.intent_id=receipt.intent_id
          AND intent.owner_id=#{checked.tenantId} AND BINARY intent.event_key=BINARY #{validatedClaim.task.eventKey}
          AND BINARY intent.notice_type=BINARY #{validatedClaim.task.noticeType}
          AND BINARY intent.source_proof_ref=BINARY #{validatedClaim.task.resultRevision}
        WHERE command.command_id=UNHEX(#{validatedClaim.task.resultRevision})
          AND command.initiator_user_id=#{validatedClaim.task.initiatorId}
          AND BINARY command.period_id=BINARY #{validatedClaim.task.sourceObjectRef} AND command.revision=2
          AND command.period_year=period.year AND command.period_month=period.month
          AND command.completed_at IS NOT NULL
          AND ((BINARY command.result_state=BINARY 'SUCCEEDED' AND command.failure_code IS NULL
                  AND command.failure_reason IS NULL AND command.original_status IS NULL)
               OR (BINARY command.result_state=BINARY 'FAILED' AND command.failure_code &gt; 0
                  AND CHAR_LENGTH(command.failure_reason) &gt; 0
                  AND BINARY command.original_status IN
                      (BINARY '进行中', BINARY '已结转', BINARY '已关账', BINARY '已结账', BINARY '停用')))
        LIMIT 2 FOR SHARE
        </script>
        """)
    List<PeriodSource> lockPeriodSourceSql(@Param("scope") NoticeInternalWriteScope scope,@Param("claim") NoticeDeliveryService.Claim claim);
    record PeriodSource(String resultState, String periodStatus, Integer agedAssetPresent, Integer newerCloseExists) { }

    default List<String> lockClosingReminderStatuses(NoticeInternalWriteScope scope, NoticeDeliveryService.Claim claim) {
        NoticeDeliveryService.Claim.requireClosingReminderSource(claim, scope);
        return scope.executeSql(NoticeSqlOperation.DELIVERY_PERIOD_SOURCE_SELECT,
            () -> lockClosingReminderStatusesSql(scope, claim));
    }

    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_PERIOD_SOURCE_SELECT)"/>
        <bind name="validatedClaim" value="@com.fms.notice.NoticeDeliveryService$Claim@requireClosingReminderSource(claim, scope)"/>
        SELECT status FROM `${checked.accountingPeriodTable}`
        WHERE year=#{validatedClaim.closingReminderYear} AND month=#{validatedClaim.closingReminderMonth}
        LIMIT 2 FOR SHARE
        </script>
        """)
    List<String> lockClosingReminderStatusesSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("claim") NoticeDeliveryService.Claim claim);

    default List<VoucherSource> lockVoucherSource(NoticeInternalWriteScope scope,NoticeDeliveryService.Claim claim) {
        claim.requireCandidateScope(scope);
        return scope.executeSql(NoticeSqlOperation.DELIVERY_VOUCHER_SOURCE_SELECT,()->lockVoucherSourceSql(scope,claim));
    }
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column="creator_user_id",javaType=Long.class),@Arg(column="status",javaType=String.class),
        @Arg(column="submission_version",javaType=Integer.class), @Arg(column="posted_at",javaType=String.class),
        @Arg(column="ever_posted",javaType=Integer.class)})
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_VOUCHER_SOURCE_SELECT)"/>
        <bind name="validatedClaim" value="@com.fms.notice.NoticeDeliveryService$Claim@requireVoucherSource(claim, scope)"/>
        SELECT creator_user_id,status,submission_version,posted_at,ever_posted FROM `${checked.deliveryVoucherSourceTable}`
        WHERE voucher_id=#{validatedClaim.voucherId} LIMIT 2 FOR SHARE
        </script>
        """)
    List<VoucherSource> lockVoucherSourceSql(@Param("scope") NoticeInternalWriteScope scope,@Param("claim") NoticeDeliveryService.Claim claim);
    record VoucherSource(Long creatorUserId, String status, Integer submissionVersion, String postedAt, Integer everPosted) { }

    default List<PendingVoucherSource> lockPendingVoucherSource(NoticeInternalWriteScope scope, NoticeDeliveryService.Claim claim) {
        NoticeDeliveryService.Claim.requirePendingVoucherSource(claim, scope);
        return scope.executeSql(NoticeSqlOperation.DELIVERY_VOUCHER_SOURCE_SELECT,
            () -> lockPendingVoucherSourceSql(scope, claim));
    }

    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column="creator_user_id", javaType=Long.class), @Arg(column="voucher_status", javaType=String.class),
        @Arg(column="submission_version", javaType=Integer.class), @Arg(column="ever_posted", javaType=Integer.class),
        @Arg(column="period_status", javaType=String.class)})
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_VOUCHER_SOURCE_SELECT)"/>
        <bind name="validatedClaim" value="@com.fms.notice.NoticeDeliveryService$Claim@requirePendingVoucherSource(claim, scope)"/>
        SELECT voucher.creator_user_id, voucher.status AS voucher_status, voucher.submission_version, voucher.ever_posted,
               CASE WHEN enabled_target.id IS NULL OR enabled_target.month IS NULL
                         OR enabled_target.month NOT BETWEEN 1 AND 12 THEN NULL
                    WHEN period.month &lt; enabled_target.month THEN '停用' ELSE period.status END AS period_status
        FROM `${checked.deliveryVoucherSourceTable}` voucher
        LEFT JOIN `${checked.accountingPeriodTable}` period ON BINARY period.id=BINARY voucher.period_id
        LEFT JOIN `${checked.deliveryVoucherEnabledPeriodTable}` enabled_period ON enabled_period.year=period.year
        LEFT JOIN `${checked.accountingPeriodTable}` enabled_target ON enabled_target.id=enabled_period.period_id
            AND enabled_target.year=period.year
        WHERE voucher.voucher_id=#{validatedClaim.voucherId}
        LIMIT 2 FOR SHARE
        </script>
        """)
    List<PendingVoucherSource> lockPendingVoucherSourceSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("claim") NoticeDeliveryService.Claim claim);

    record PendingVoucherSource(Long creatorUserId, String status, Integer submissionVersion, Integer everPosted, String periodStatus) { }

    default List<CrossAuthorizationSource> lockCrossAuthorizationSource(NoticeInternalWriteScope scope,
            NoticeDeliveryService.Claim claim) {
        claim.requireCandidateScope(scope);
        return scope.executeSql(NoticeSqlOperation.DELIVERY_FIXED_EVENT_SOURCE_SELECT,
            () -> lockCrossAuthorizationSourceSql(scope, claim));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "status", javaType = String.class), @Arg(column = "revision", javaType = Long.class)})
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_FIXED_EVENT_SOURCE_SELECT)"/>
        <bind name="validatedClaim" value="@com.fms.notice.NoticeDeliveryService$Claim@requireCrossAuthorizationSource(claim, scope)"/>
        SELECT status, revision FROM cross_tenant_authorization
        WHERE id=#{validatedClaim.crossAuthorizationId} AND target_tenant_id=#{checked.tenantId}
        LIMIT 2 FOR SHARE
        </script>
        """)
    List<CrossAuthorizationSource> lockCrossAuthorizationSourceSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("claim") NoticeDeliveryService.Claim claim);
    record CrossAuthorizationSource(String status, Long revision) { }

    default Integer lockInitializationCompleted(NoticeInternalWriteScope scope, NoticeDeliveryService.Claim claim) {
        NoticeDeliveryService.Claim.requireInitializationSource(claim, scope);
        return scope.executeSql(NoticeSqlOperation.DELIVERY_FIXED_EVENT_SOURCE_SELECT, () -> lockInitializationCompletedSql(scope, claim));
    }

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_FIXED_EVENT_SOURCE_SELECT)"/>
        <bind name="proof" value="@com.fms.notice.NoticeDeliveryService$Claim@requireInitializationSource(claim, scope).initializationSource"/>
        """ + InitializationNoticeSource.COMPLETED + " FROM `${checked.tenantInitializationConfigTable}` WHERE id=1 FOR SHARE </script>")
    Integer lockInitializationCompletedSql(@Param("scope") NoticeInternalWriteScope scope, @Param("claim") NoticeDeliveryService.Claim claim);

    default int insertAttempt(NoticeInternalWriteScope scope,PendingTask task,byte[] worker,byte[] claimRevision) {
        return scope.executeSql(NoticeSqlOperation.DELIVERY_ATTEMPT_INSERT,() -> insertAttemptSql(scope,task,worker,claimRevision));
    }
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_ATTEMPT_INSERT)"/>
        INSERT INTO `${checked.noticeDeliveryAttemptTable}` (task_id,attempt_no,fence,worker_ref,claim_qualification_revision,revision)
        SELECT task_id,attempt_no+1,fence+1,#{worker,jdbcType=VARBINARY},#{claimRevision,jdbcType=VARBINARY},1 FROM `${checked.noticeChannelTaskTable}`
        WHERE task_id=#{task.taskId} AND state IN ('PENDING','RETRY_WAIT') AND due_at &lt;= UTC_TIMESTAMP(6)
          AND revision=#{task.revision} AND fence=#{task.fence} AND attempt_no=#{task.attemptNo}
          AND current_attempt_id IS NULL AND lease_owner IS NULL AND lease_until IS NULL
        </script>
        """)
    int insertAttemptSql(@Param("scope") NoticeInternalWriteScope scope,@Param("task") PendingTask task,
        @Param("worker") byte[] worker,@Param("claimRevision") byte[] claimRevision);

    default List<Long> attemptId(NoticeInternalWriteScope scope,PendingTask task) {
        return scope.executeSql(NoticeSqlOperation.DELIVERY_ATTEMPT_SELECT,() -> attemptIdSql(scope,task));
    }
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_ATTEMPT_SELECT)"/>
        SELECT attempt_id FROM `${checked.noticeDeliveryAttemptTable}`
        WHERE task_id=#{task.taskId} AND attempt_no=#{task.attemptNo}+1 AND fence=#{task.fence}+1 LIMIT 2
        </script>
        """)
    List<Long> attemptIdSql(@Param("scope") NoticeInternalWriteScope scope,@Param("task") PendingTask task);

    default int claimTask(NoticeInternalWriteScope scope,PendingTask task,long attemptId,byte[] worker) {
        return scope.executeSql(NoticeSqlOperation.DELIVERY_CLAIM_UPDATE,() -> claimTaskSql(scope,task,attemptId,worker));
    }
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_CLAIM_UPDATE)"/>
        UPDATE `${checked.noticeChannelTaskTable}` SET state='CLAIMED',attempt_no=attempt_no+1,fence=fence+1,
            current_attempt_id=#{attemptId},lease_owner=#{worker,jdbcType=VARBINARY},
            lease_until=DATE_ADD(UTC_TIMESTAMP(6), INTERVAL 60 SECOND),revision=revision+1,reason_code=NULL
        WHERE task_id=#{task.taskId} AND state IN ('PENDING','RETRY_WAIT') AND due_at &lt;= UTC_TIMESTAMP(6)
          AND revision=#{task.revision} AND fence=#{task.fence} AND attempt_no=#{task.attemptNo}
          AND current_attempt_id IS NULL AND lease_owner IS NULL AND lease_until IS NULL
        </script>
        """)
    int claimTaskSql(@Param("scope") NoticeInternalWriteScope scope,@Param("task") PendingTask task,
        @Param("attemptId") long attemptId,@Param("worker") byte[] worker);

    default int permitAttempt(NoticeInternalWriteScope scope,NoticeDeliveryService.Claim claim,byte[] permit) {
        return scope.executeSql(NoticeSqlOperation.DELIVERY_PERMIT_ATTEMPT,() -> permitAttemptSql(scope,claim,permit));
    }
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_PERMIT_ATTEMPT)"/>
        UPDATE `${checked.noticeDeliveryAttemptTable}` attempt
        JOIN `${checked.noticeChannelTaskTable}` task ON task.task_id=attempt.task_id
        JOIN `${checked.noticeRecipientReceiptTable}` receipt ON receipt.receipt_id=task.receipt_id
        JOIN `${checked.noticeEventIntentTable}` intent ON intent.intent_id=receipt.intent_id
        SET attempt.send_permit=#{permit,jdbcType=BINARY},attempt.permitted_at=UTC_TIMESTAMP(6),
            attempt.application_ref=task.application_ref,attempt.application_revision=task.application_revision,
            attempt.source_identity_epoch=task.source_identity_epoch,attempt.target_binding_ref=task.target_binding_ref,
            attempt.binding_revision=task.binding_revision,attempt.payload_revision=task.payload_revision,
            attempt.payload_digest=task.payload_digest,attempt.revision=attempt.revision+1
        WHERE attempt.attempt_id=#{claim.attemptId} AND attempt.task_id=#{claim.task.taskId}
          AND attempt.attempt_no=#{claim.attemptNo} AND attempt.fence=#{claim.fence}
          AND BINARY attempt.worker_ref=BINARY #{claim.worker,jdbcType=VARBINARY}
          AND attempt.revision=1 AND attempt.send_permit IS NULL AND attempt.permitted_at IS NULL
          AND attempt.result_code IS NULL
          AND attempt.claim_qualification_revision=#{claim.claimQualificationRevision,jdbcType=VARBINARY}
          AND task.state='CLAIMED' AND task.current_attempt_id=attempt.attempt_id AND task.fence=attempt.fence
          AND task.revision=#{claim.claimedRevision} AND BINARY task.lease_owner=BINARY #{claim.worker,jdbcType=VARBINARY}
          AND task.lease_until &gt; DATE_ADD(UTC_TIMESTAMP(6), INTERVAL 35 SECOND) AND task.receipt_id=#{claim.task.receiptId}
          AND receipt.recipient_user_id=#{claim.recipientUserId} AND BINARY receipt.event_key=BINARY #{claim.task.eventKey}
          AND BINARY receipt.notice_type=BINARY #{claim.task.noticeType} AND receipt.outcome='QUEUED'
          AND BINARY intent.source_code=BINARY #{claim.task.sourceCode}
          AND intent.state='PERSISTED' AND intent.owner_id=#{checked.tenantId}
          AND BINARY intent.event_key=BINARY receipt.event_key AND BINARY intent.notice_type=BINARY receipt.notice_type
          AND BINARY intent.source_object_ref=BINARY #{claim.task.sourceObjectRef}
          AND BINARY intent.initiator_kind=BINARY #{claim.task.initiatorKind}
          AND (intent.initiator_id=#{claim.task.initiatorId,jdbcType=BIGINT}
              OR (intent.initiator_id IS NULL AND #{claim.task.initiatorId,jdbcType=BIGINT} IS NULL))
          AND BINARY intent.result_revision=BINARY #{claim.task.resultRevision}
          AND BINARY intent.source_proof_ref &lt;=&gt; BINARY #{claim.task.sourceProofRef,jdbcType=LONGVARCHAR}
          AND BINARY task.application_ref=BINARY #{claim.task.applicationRef,jdbcType=LONGVARBINARY}
          AND task.application_revision=#{claim.task.applicationRevision}
          AND task.source_identity_epoch=#{claim.task.sourceIdentityEpoch,jdbcType=BINARY}
          AND task.target_binding_ref=#{claim.task.targetBindingRef,jdbcType=VARBINARY}
          AND task.binding_revision=#{claim.task.bindingRevision,jdbcType=VARBINARY}
          AND BINARY task.payload_ref=BINARY #{claim.task.payloadRef}
          AND BINARY task.payload_summary=BINARY #{claim.task.payloadSummary}
          AND BINARY task.payload_target=BINARY #{claim.task.payloadTarget}
          AND task.payload_revision=#{claim.task.payloadRevision} AND task.payload_digest=#{claim.task.payloadDigest,jdbcType=BINARY}
        </script>
        """)
    int permitAttemptSql(@Param("scope") NoticeInternalWriteScope scope,@Param("claim") NoticeDeliveryService.Claim claim,
        @Param("permit") byte[] permit);

    default int permitTask(NoticeInternalWriteScope scope,NoticeDeliveryService.Claim claim,byte[] permit) {
        return scope.executeSql(NoticeSqlOperation.DELIVERY_PERMIT_TASK,() -> permitTaskSql(scope,claim,permit));
    }
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_PERMIT_TASK)"/>
        UPDATE `${checked.noticeChannelTaskTable}` task
        JOIN `${checked.noticeDeliveryAttemptTable}` attempt ON attempt.attempt_id=task.current_attempt_id AND attempt.task_id=task.task_id
        SET task.state='IN_FLIGHT',task.revision=task.revision+1,task.reason_code=NULL
        WHERE task.task_id=#{claim.task.taskId} AND task.state='CLAIMED' AND task.fence=#{claim.fence}
          AND task.revision=#{claim.claimedRevision} AND task.lease_until &gt; DATE_ADD(UTC_TIMESTAMP(6), INTERVAL 35 SECOND)
          AND BINARY task.lease_owner=BINARY #{claim.worker,jdbcType=VARBINARY}
          AND attempt.attempt_id=#{claim.attemptId} AND attempt.fence=#{claim.fence} AND attempt.attempt_no=task.attempt_no
          AND attempt.revision=2 AND attempt.permitted_at IS NOT NULL
          AND attempt.send_permit=#{permit,jdbcType=BINARY} AND attempt.result_code IS NULL
        </script>
        """)
    int permitTaskSql(@Param("scope") NoticeInternalWriteScope scope,@Param("claim") NoticeDeliveryService.Claim claim,
        @Param("permit") byte[] permit);

    default int blockPending(NoticeInternalWriteScope scope,PendingTask task,String reason) {
        return scope.executeSql(NoticeSqlOperation.DELIVERY_BLOCK_TASK,() -> blockPendingSql(scope,task,reason));
    }
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_BLOCK_TASK)"/>
        UPDATE `${checked.noticeChannelTaskTable}` SET
          state=CASE WHEN #{reason} IN ('PAYLOAD_FORBIDDEN','RETRY_EXHAUSTED') THEN 'FAILED' ELSE 'BLOCKED' END,
          reason_code=#{reason},revision=revision+1
        WHERE task_id=#{task.taskId} AND state IN ('PENDING','RETRY_WAIT') AND revision=#{task.revision}
          AND fence=#{task.fence} AND attempt_no=#{task.attemptNo}
          AND current_attempt_id IS NULL AND lease_owner IS NULL AND lease_until IS NULL
        </script>
        """)
    int blockPendingSql(@Param("scope") NoticeInternalWriteScope scope,@Param("task") PendingTask task,@Param("reason") String reason);

    default int blockClaim(NoticeInternalWriteScope scope,NoticeDeliveryService.Claim claim,String reason) {
        int attempt=scope.executeSql(NoticeSqlOperation.DELIVERY_BLOCK_TASK,() -> blockAttemptSql(scope,claim,reason));
        if(attempt!=1)return attempt;
        return scope.executeSql(NoticeSqlOperation.DELIVERY_BLOCK_TASK,() -> blockClaimSql(scope,claim,reason));
    }
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_BLOCK_TASK)"/>
        UPDATE `${checked.noticeDeliveryAttemptTable}` attempt
        JOIN `${checked.noticeChannelTaskTable}` task ON attempt.attempt_id=task.current_attempt_id AND attempt.task_id=task.task_id
        SET attempt.result_code=#{reason},attempt.revision=attempt.revision+1
        WHERE task.task_id=#{claim.task.taskId} AND task.state='CLAIMED' AND task.fence=#{claim.fence}
          AND task.revision=#{claim.claimedRevision} AND task.lease_until &gt; UTC_TIMESTAMP(6)
          AND BINARY task.lease_owner=BINARY #{claim.worker,jdbcType=VARBINARY}
          AND attempt.attempt_id=#{claim.attemptId} AND attempt.fence=#{claim.fence}
          AND attempt.revision=1 AND attempt.send_permit IS NULL AND attempt.permitted_at IS NULL
          AND attempt.result_code IS NULL
        </script>
        """)
    int blockAttemptSql(@Param("scope") NoticeInternalWriteScope scope,@Param("claim") NoticeDeliveryService.Claim claim,
        @Param("reason") String reason);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_BLOCK_TASK)"/>
        UPDATE `${checked.noticeChannelTaskTable}` task
        JOIN `${checked.noticeDeliveryAttemptTable}` attempt ON attempt.attempt_id=task.current_attempt_id AND attempt.task_id=task.task_id
        SET task.state='BLOCKED',task.reason_code=#{reason},task.revision=task.revision+1,
            task.lease_owner=NULL,task.lease_until=NULL
        WHERE task.task_id=#{claim.task.taskId} AND task.state='CLAIMED' AND task.fence=#{claim.fence}
          AND task.revision=#{claim.claimedRevision} AND task.lease_until &gt; UTC_TIMESTAMP(6)
          AND BINARY task.lease_owner=BINARY #{claim.worker,jdbcType=VARBINARY}
          AND attempt.attempt_id=#{claim.attemptId} AND attempt.fence=#{claim.fence}
          AND attempt.send_permit IS NULL AND attempt.result_code=#{reason}
        </script>
        """)
    int blockClaimSql(@Param("scope") NoticeInternalWriteScope scope,@Param("claim") NoticeDeliveryService.Claim claim,
        @Param("reason") String reason);

    default int recordObservation(NoticeInternalWriteScope scope,NoticeDeliveryService.Claim claim,byte[] permit,String result) {
        return scope.executeSql(NoticeSqlOperation.DELIVERY_RESULT_ATTEMPT,() -> recordObservationSql(scope,claim,permit,result));
    }
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_RESULT_ATTEMPT)"/>
        UPDATE `${checked.noticeDeliveryAttemptTable}` attempt
        JOIN `${checked.noticeChannelTaskTable}` task ON task.task_id=attempt.task_id
        SET attempt.observations=JSON_ARRAY_APPEND(COALESCE(attempt.observations,JSON_ARRAY()),'$',
                JSON_OBJECT('result',#{result},'fence',#{claim.fence})),
            attempt.result_code=CASE WHEN """ + CURRENT_PERMIT_MATCH + """
                AND (attempt.result_code IS NULL OR attempt.result_code='UNKNOWN') THEN #{result} ELSE attempt.result_code END,
            attempt.revision=attempt.revision+1
        WHERE attempt.attempt_id=#{claim.attemptId} AND attempt.task_id=#{claim.task.taskId}
          AND attempt.fence=#{claim.fence} AND attempt.attempt_no=#{claim.attemptNo}
          AND attempt.send_permit=#{permit,jdbcType=BINARY} AND attempt.permitted_at IS NOT NULL
          AND BINARY attempt.worker_ref=BINARY #{claim.worker,jdbcType=VARBINARY}
          AND BINARY attempt.application_ref=BINARY #{claim.task.applicationRef,jdbcType=LONGVARBINARY}
          AND attempt.application_revision=#{claim.task.applicationRevision}
          AND attempt.source_identity_epoch=#{claim.task.sourceIdentityEpoch,jdbcType=BINARY}
          AND attempt.target_binding_ref=#{claim.task.targetBindingRef,jdbcType=VARBINARY}
          AND attempt.binding_revision=#{claim.task.bindingRevision,jdbcType=VARBINARY}
          AND attempt.payload_revision=#{claim.task.payloadRevision} AND attempt.payload_digest=#{claim.task.payloadDigest,jdbcType=BINARY}
          AND (attempt.observations IS NULL OR JSON_TYPE(attempt.observations)='ARRAY')
        </script>
        """)
    int recordObservationSql(@Param("scope") NoticeInternalWriteScope scope,@Param("claim") NoticeDeliveryService.Claim claim,
        @Param("permit") byte[] permit,@Param("result") String result);

    default int applyObservation(NoticeInternalWriteScope scope,NoticeDeliveryService.Claim claim,byte[] permit,String result) {
        return scope.executeSql(NoticeSqlOperation.DELIVERY_RESULT_TASK,() -> applyObservationSql(scope,claim,permit,result));
    }
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_RESULT_TASK)"/>
        <bind name="maxAttempts" value="@com.fms.notice.NoticeDeliveryMapper@MAX_DELIVERY_ATTEMPTS"/>
        UPDATE `${checked.noticeChannelTaskTable}` task
        JOIN `${checked.noticeDeliveryAttemptTable}` attempt ON attempt.attempt_id=task.current_attempt_id AND attempt.task_id=task.task_id
        SET task.state=CASE WHEN #{result}='ACCEPTED' THEN 'ACCEPTED'
              WHEN #{result}='NOT_SENT_RETRYABLE' AND task.attempt_no &lt; #{maxAttempts} THEN 'RETRY_WAIT'
              WHEN #{result} IN ('FAILED','NOT_SENT_RETRYABLE') THEN 'FAILED' ELSE 'UNKNOWN' END,
            task.reason_code=CASE WHEN #{result}='ACCEPTED' THEN NULL
              WHEN #{result}='NOT_SENT_RETRYABLE' AND task.attempt_no &gt;= #{maxAttempts} THEN 'RETRY_EXHAUSTED'
              WHEN #{result}='UNKNOWN' THEN 'RESULT_UNKNOWN' ELSE #{result} END,
            task.due_at=CASE WHEN #{result}='NOT_SENT_RETRYABLE' AND task.attempt_no &lt; #{maxAttempts}
                THEN """ + RETRY_DUE_AT_SQL + """
                ELSE task.due_at END,
            task.current_attempt_id=CASE WHEN #{result}='NOT_SENT_RETRYABLE' AND task.attempt_no &lt; #{maxAttempts}
                THEN NULL ELSE task.current_attempt_id END,
            task.lease_owner=NULL,task.lease_until=NULL,task.revision=task.revision+1
        WHERE task.task_id=#{claim.task.taskId} AND """ + CURRENT_PERMIT_MATCH + """
          AND (task.state='IN_FLIGHT' OR #{result} != 'UNKNOWN')
          AND attempt.attempt_id=#{claim.attemptId} AND attempt.fence=#{claim.fence} AND attempt.attempt_no=#{claim.attemptNo}
          AND attempt.send_permit=#{permit,jdbcType=BINARY} AND BINARY attempt.worker_ref=BINARY #{claim.worker,jdbcType=VARBINARY}
          AND attempt.permitted_at IS NOT NULL AND attempt.result_code=#{result}
        </script>
        """)
    int applyObservationSql(@Param("scope") NoticeInternalWriteScope scope,@Param("claim") NoticeDeliveryService.Claim claim,
        @Param("permit") byte[] permit,@Param("result") String result);

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    record PendingTask(Long taskId,Long receiptId,Integer attemptNo,Long fence,Long revision,Long recipientUserId,
            String eventKey,String noticeType,String sourceCode,String sourceObjectRef,String initiatorKind,Long initiatorId,
            String resultRevision,String sourceProofRef,byte[] applicationRef,Long applicationRevision,byte[] sourceIdentityEpoch,
            byte[] targetBindingRef,byte[] bindingRevision,String payloadRef,String payloadSummary,String payloadTarget,
            Long payloadRevision,byte[] payloadDigest) {
        public PendingTask {
            applicationRef=copy(applicationRef);sourceIdentityEpoch=copy(sourceIdentityEpoch);targetBindingRef=copy(targetBindingRef);
            bindingRevision=copy(bindingRevision);payloadDigest=copy(payloadDigest);
        }
        private static byte[] copy(byte[] value){return value==null?null:value.clone();}
        @Override public byte[] applicationRef(){return copy(applicationRef);}
        @Override public byte[] sourceIdentityEpoch(){return copy(sourceIdentityEpoch);}
        @Override public byte[] targetBindingRef(){return copy(targetBindingRef);}
        @Override public byte[] bindingRevision(){return copy(bindingRevision);}
        @Override public byte[] payloadDigest(){return copy(payloadDigest);}
        @Override public String toString(){return "PendingTask[通知固定来源任务]";}
    }

    record TenantCandidate(Long tenantId, String tenantCode, String status) { }
    record ExpiredLease(Long taskId, String state, Long currentAttemptId, Long fence, Long revision) { }
}
