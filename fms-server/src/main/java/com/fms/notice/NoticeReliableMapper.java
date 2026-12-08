package com.fms.notice;

import com.fms.tenant.TenantTableRouteService.NoticeInternalWriteScope;
import com.fms.tenant.TenantTableRouteService.NoticeSqlOperation;
import com.fms.wecom.WecomNoticeBindingService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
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

/** 来源范围固定的通知意图及逐人幂等收据。 */
@Mapper
public interface NoticeReliableMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "intent_id", javaType = Long.class, id = true),
        @Arg(column = "event_key", javaType = String.class),
        @Arg(column = "notice_type", javaType = String.class),
        @Arg(column = "owner_id", javaType = Long.class), @Arg(column="source_code",javaType=String.class),
        @Arg(column="source_object_ref",javaType=String.class), @Arg(column="result_revision",javaType=String.class),
        @Arg(column="initiator_kind",javaType=String.class), @Arg(column="initiator_id",javaType=Long.class),
        @Arg(column="source_proof_ref",javaType=String.class)
    })
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@INTENT_LOOKUP)"/>
        SELECT intent_id, event_key, notice_type, owner_id,source_code,source_object_ref,result_revision,
               initiator_kind,initiator_id,source_proof_ref
        FROM `${checkedScope.noticeEventIntentTable}`
        WHERE BINARY event_key=BINARY #{eventKey} AND BINARY notice_type=BINARY #{noticeType}
          AND owner_id=#{ownerId} AND state='PERSISTED'
        <if test="checkedScope.platformIdentity">AND owner_id=#{checkedScope.identityId}</if>
        <if test="!checkedScope.platformIdentity">AND owner_id=#{checkedScope.tenantId}</if>
        LIMIT 2
        </script>
        """)
    List<Intent> findIntentSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("eventKey") String eventKey, @Param("noticeType") String noticeType,
        @Param("ownerId") long ownerId);

    default List<Intent> findIntent(NoticeInternalWriteScope scope, String eventKey, String noticeType, long ownerId) {
        return scope.executeSql(NoticeSqlOperation.INTENT_LOOKUP,
            () -> findIntentSql(scope, eventKey, noticeType, ownerId));
    }

    default int insertIntent(NoticeInternalWriteScope scope, String eventKey, String noticeType, long ownerId,
        String sourceObjectRef, String resultRevision) {
        if (scope.getPublishSource() != com.fms.tenant.TenantTableRouteService.NoticePublishSource.PASSWORD_EXPIRATION
            || (scope.isPlatformIdentity() ? scope.getIdentityId() != ownerId
                : scope.getTenantId() == null || scope.getTenantId() != ownerId)) {
            throw new IllegalStateException("密码通知来源不匹配");
        }
        return scope.executeSql(NoticeSqlOperation.INTENT_INSERT,
            () -> insertIntentSql(scope, scope.getPublishSource().name(), eventKey, noticeType, ownerId,
                sourceObjectRef, resultRevision));
    }

    default int insertPeriodIntent(NoticeInternalWriteScope scope,
            com.fms.period.AccountingPeriodCloseCoordinator.ResultProof proof, NoticeType type, String noEligibleReason) {
        NoticeInternalPersistenceService.PeriodCandidate.requireNoticeType(proof, scope, type);
        if(noEligibleReason!=null && !java.util.Set.of("SOURCE_UNPROVEN","NO_ELIGIBLE_RECIPIENT").contains(noEligibleReason))
            throw new IllegalArgumentException("结账通知无接收人原因无效");
        return scope.executeSql(NoticeSqlOperation.INTENT_INSERT, () -> insertPeriodIntentSql(scope, proof, type, noEligibleReason));
    }

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@INTENT_INSERT)"/>
        <bind name="checkedProof" value="@com.fms.notice.NoticeInternalPersistenceService$PeriodCandidate@requireSource(proof, scope)"/>
        <bind name="noticeType" value="@com.fms.notice.NoticeInternalPersistenceService$PeriodCandidate@requireNoticeType(proof, scope, type)"/>
        INSERT INTO `${checkedScope.noticeEventIntentTable}`
          (source_code,event_key,notice_type,owner_id,source_object_ref,result_revision,source_proof_ref,
           initiator_kind,initiator_id,state,reason_code,revision)
        VALUES (#{checkedScope.publishSource},#{checkedProof.eventKey},#{noticeType},
          #{checkedScope.tenantId},#{checkedProof.periodId},#{checkedProof.commandReference},#{checkedProof.commandReference},
          'USER',#{checkedProof.actorUserId},'PERSISTED',
          #{noEligibleReason,jdbcType=VARCHAR},1)
        </script>
        """)
    int insertPeriodIntentSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("proof") com.fms.period.AccountingPeriodCloseCoordinator.ResultProof proof,
        @Param("type") NoticeType type, @Param("noEligibleReason") String noEligibleReason);

    default int insertVoucherReturnIntent(NoticeInternalWriteScope scope,
            com.fms.voucher.VoucherService.VoucherReviewReturnProof proof,String reason) {
        NoticeInternalPersistenceService.VoucherCandidate.requireSource(proof,scope);
        if(reason!=null && !java.util.Set.of("SOURCE_UNPROVEN","NO_ELIGIBLE_RECIPIENT").contains(reason))throw new IllegalArgumentException("凭证通知原因无效");
        return scope.executeSql(NoticeSqlOperation.INTENT_INSERT,()->insertVoucherReturnIntentSql(scope,proof,reason));
    }
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@INTENT_INSERT)"/>
        <bind name="checkedProof" value="@com.fms.notice.NoticeInternalPersistenceService$VoucherCandidate@requireSource(proof, scope)"/>
        INSERT INTO `${checkedScope.noticeEventIntentTable}`
          (source_code,event_key,notice_type,owner_id,source_object_ref,result_revision,source_proof_ref,initiator_kind,initiator_id,state,reason_code,revision)
        VALUES ('VOUCHER',CONCAT('voucher:',#{checkedProof.voucherId},':review-returned:',#{checkedProof.submissionVersion}),
          'VOUCHER_REVIEW_RETURNED',#{checkedScope.tenantId},CAST(#{checkedProof.voucherId} AS CHAR),
          CAST(#{checkedProof.submissionVersion} AS CHAR),#{checkedProof.sourceProofRef,jdbcType=LONGVARCHAR},
          'USER',#{checkedProof.actorUserId},'PERSISTED',#{reason,jdbcType=VARCHAR},1)
        </script>
        """)
    int insertVoucherReturnIntentSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("proof") com.fms.voucher.VoucherService.VoucherReviewReturnProof proof,@Param("reason") String reason);
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@INTENT_INSERT)"/>
        INSERT INTO `${checkedScope.noticeEventIntentTable}`
            (source_code, event_key, notice_type, owner_id, source_object_ref, result_revision,
             initiator_kind, state, revision)
        SELECT #{sourceCode}, #{eventKey}, #{noticeType}, #{ownerId}, #{sourceObjectRef}, #{resultRevision},
               'SYSTEM', 'PERSISTED', 1
        <choose>
          <when test="checkedScope.platformIdentity">WHERE #{ownerId}=#{checkedScope.identityId}</when>
          <otherwise>WHERE #{ownerId}=#{checkedScope.tenantId}</otherwise>
        </choose>
        </script>
        """)
    int insertIntentSql(@Param("scope") NoticeInternalWriteScope scope, @Param("sourceCode") String sourceCode,
        @Param("eventKey") String eventKey, @Param("noticeType") String noticeType, @Param("ownerId") long ownerId,
        @Param("sourceObjectRef") String sourceObjectRef, @Param("resultRevision") String resultRevision);

    default int insertClosureIntent(NoticeInternalWriteScope scope, NoticeInternalPersistenceService.ClosureEvent event, String reason) {
        event.require(scope);
        return scope.executeSql(NoticeSqlOperation.INTENT_INSERT, () -> insertClosureIntentSql(scope, event, reason));
    }

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@INTENT_INSERT)"/>
        <bind name="source" value="@com.fms.notice.NoticeInternalPersistenceService$ClosureEvent@requireForSql(event, scope)"/>
        INSERT INTO `${checked.noticeEventIntentTable}`
          (source_code,event_key,notice_type,owner_id,source_object_ref,result_revision,source_proof_ref,
           initiator_kind,initiator_id,state,reason_code,revision)
        VALUES (#{source.source},#{source.eventKey},#{source.noticeType},#{checked.tenantId},#{source.objectRef},#{source.resultRevision},
          #{source.sourceProofRef,jdbcType=LONGVARCHAR},#{source.initiatorKind},#{source.initiatorId,jdbcType=BIGINT},
          'PERSISTED',#{reason,jdbcType=VARCHAR},1)
        </script>
        """)
    int insertClosureIntentSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("event") NoticeInternalPersistenceService.ClosureEvent event, @Param("reason") String reason);

    default List<Receipt> findReceipt(NoticeInternalWriteScope scope, long userId, String eventKey,
        String noticeType) {
        return scope.executeSql(NoticeSqlOperation.RECEIPT_LOOKUP,
            () -> findReceiptSql(scope, userId, eventKey, noticeType));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "noticeReliableReceipt")
    @ConstructorArgs({
        @Arg(column = "receipt_id", javaType = Long.class, id = true),
        @Arg(column = "intent_id", javaType = Long.class),
        @Arg(column = "recipient_user_id", javaType = Long.class),
        @Arg(column = "event_key", javaType = String.class),
        @Arg(column = "notice_type", javaType = String.class),
        @Arg(column = "notice_id", javaType = Long.class),
        @Arg(column = "outcome", javaType = String.class),
        @Arg(column = "preference_revision", javaType = String.class),
        @Arg(column = "reason_code", javaType = String.class)
    })
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@RECEIPT_LOOKUP)"/>
        SELECT receipt_id, intent_id, recipient_user_id, event_key, notice_type, notice_id, outcome,
               preference_revision, reason_code
        FROM `${checkedScope.noticeRecipientReceiptTable}`
        WHERE recipient_user_id=#{userId} AND BINARY notice_type=BINARY #{noticeType}
          AND BINARY event_key=BINARY #{eventKey}
        <if test="checkedScope.platformIdentity">AND recipient_user_id=#{checkedScope.identityId}</if>
        LIMIT 2
        </script>
        """)
    List<Receipt> findReceiptSql(@Param("scope") NoticeInternalWriteScope scope, @Param("userId") long userId,
        @Param("eventKey") String eventKey, @Param("noticeType") String noticeType);

    default List<Receipt> findReceiptForNotice(NoticeInternalWriteScope scope, long userId, long noticeId) {
        return scope.executeSql(NoticeSqlOperation.RECEIPT_LOOKUP,
            () -> findReceiptForNoticeSql(scope, userId, noticeId));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("noticeReliableReceipt")
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@RECEIPT_LOOKUP)"/>
        SELECT receipt_id, intent_id, recipient_user_id, event_key, notice_type, notice_id, outcome,
               preference_revision, reason_code
        FROM `${checkedScope.noticeRecipientReceiptTable}`
        WHERE recipient_user_id=#{userId} AND notice_id=#{noticeId}
        <if test="checkedScope.platformIdentity">AND recipient_user_id=#{checkedScope.identityId}</if>
        LIMIT 2
        </script>
        """)
    List<Receipt> findReceiptForNoticeSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("userId") long userId, @Param("noticeId") long noticeId);

    default int insertReceipt(NoticeInternalWriteScope scope, long intentId, long userId, String eventKey,
        String noticeType, String preferenceRevision, Long noticeId, String outcome, String reasonCode) {
        return scope.executeSql(NoticeSqlOperation.RECEIPT_INSERT,
            () -> insertReceiptSql(scope, intentId, userId, eventKey, noticeType, preferenceRevision,
                noticeId, outcome, reasonCode));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@RECEIPT_INSERT)"/>
        INSERT INTO `${checkedScope.noticeRecipientReceiptTable}`
          (intent_id, recipient_user_id, event_key, notice_type, preference_revision, notice_id, outcome, reason_code)
        SELECT #{intentId}, #{userId}, #{eventKey}, #{noticeType}, #{preferenceRevision}, #{noticeId},
               #{outcome}, #{reasonCode}
        <if test="checkedScope.platformIdentity">WHERE #{userId}=#{checkedScope.identityId}</if>
        </script>
        """)
    int insertReceiptSql(@Param("scope") NoticeInternalWriteScope scope, @Param("intentId") long intentId,
        @Param("userId") long userId, @Param("eventKey") String eventKey, @Param("noticeType") String noticeType,
        @Param("preferenceRevision") String preferenceRevision, @Param("noticeId") Long noticeId,
        @Param("outcome") String outcome, @Param("reasonCode") String reasonCode);

    default int insertPasswordChannelTask(NoticeInternalWriteScope scope, long receiptId,
            WecomNoticeBindingService.Binding binding) {
        if (receiptId <= 0 || binding == null) throw new IllegalStateException("通知渠道事实缺失");
        binding.requireSource(scope);
        byte[] digest = passwordPayloadDigest(binding.getUserId());
        return scope.executeSql(NoticeSqlOperation.DELIVERY_TASK_INSERT,
            () -> insertPasswordChannelTaskSql(scope, receiptId, binding, digest));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_TASK_INSERT)"/>
        <bind name="checkedBinding" value="@com.fms.wecom.WecomNoticeBindingService$Binding@requireForSql(binding, scope)"/>
        INSERT INTO `${checkedScope.noticeChannelTaskTable}`
          (receipt_id, channel, application_ref, application_revision, source_identity_epoch, target_binding_ref, binding_revision,
           payload_ref, payload_summary, payload_target, payload_revision, payload_digest,
           state, attempt_no, fence, due_at, revision)
        SELECT receipt.receipt_id, 'WECOM', #{checkedBinding.applicationRef,jdbcType=LONGVARBINARY},
               #{checkedBinding.applicationRevision}, #{checkedBinding.sourceIdentityEpoch,jdbcType=BINARY},
               #{checkedBinding.targetRef,jdbcType=VARBINARY},
               #{checkedBinding.bindingRevision,jdbcType=VARBINARY}, CAST(receipt.receipt_id AS CHAR),
               '您的登录密码将在 7 天后过期，请及时修改。', '/change-password', 1, #{digest,jdbcType=BINARY},
               'PENDING', 0, 0, UTC_TIMESTAMP(6), 1
        FROM `${checkedScope.noticeRecipientReceiptTable}` receipt
        WHERE receipt.receipt_id=#{receiptId} AND receipt.recipient_user_id=#{checkedBinding.userId}
          AND BINARY receipt.event_key=BINARY #{checkedBinding.eventKey}
          AND BINARY receipt.notice_type=BINARY 'PASSWORD_EXPIRING' AND receipt.outcome='QUEUED'
        </script>
        """)
    int insertPasswordChannelTaskSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("receiptId") long receiptId, @Param("binding") WecomNoticeBindingService.Binding binding,
        @Param("digest") byte[] digest);

    default int insertPeriodChannelTask(NoticeInternalWriteScope scope,
            com.fms.period.AccountingPeriodCloseCoordinator.ResultProof proof, NoticeType type, long receiptId,
            WecomNoticeBindingService.Binding binding) {
        NoticeInternalPersistenceService.PeriodCandidate.requireNoticeType(proof, scope, type);
        if(receiptId<=0 || binding==null)throw new IllegalStateException("结账通知渠道事实缺失");
        binding.requireSource(scope);
        if (!proof.eventKey().equals(binding.getEventKey())) throw new IllegalStateException("结账通知内容不符");
        byte[] digest = periodPayloadDigest(type.name(), binding.getUserId());
        return scope.executeSql(NoticeSqlOperation.DELIVERY_TASK_INSERT,
            () -> insertPeriodChannelTaskSql(scope, proof, type, receiptId, binding, digest));
    }
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_TASK_INSERT)"/>
        <bind name="checkedProof" value="@com.fms.notice.NoticeInternalPersistenceService$PeriodCandidate@requireSource(proof, scope)"/>
        <bind name="noticeType" value="@com.fms.notice.NoticeInternalPersistenceService$PeriodCandidate@requireNoticeType(proof, scope, type)"/>
        <bind name="content" value="@com.fms.notice.NoticeReliableMapper@periodSummary(noticeType)"/>
        <bind name="target" value="@com.fms.notice.NoticeReliableMapper@periodTarget(noticeType)"/>
        <bind name="checkedBinding" value="@com.fms.wecom.WecomNoticeBindingService$Binding@requireForSql(binding, scope)"/>
        INSERT INTO `${checkedScope.noticeChannelTaskTable}`
          (receipt_id,channel,application_ref,application_revision,source_identity_epoch,target_binding_ref,binding_revision,
           payload_ref,payload_summary,payload_target,payload_revision,payload_digest,state,attempt_no,fence,due_at,revision)
        SELECT receipt.receipt_id,'WECOM',#{checkedBinding.applicationRef,jdbcType=LONGVARBINARY},
               #{checkedBinding.applicationRevision},#{checkedBinding.sourceIdentityEpoch,jdbcType=BINARY},
               #{checkedBinding.targetRef,jdbcType=VARBINARY},#{checkedBinding.bindingRevision,jdbcType=VARBINARY},
               CAST(receipt.receipt_id AS CHAR),#{content},#{target},1,#{digest,jdbcType=BINARY},
               'PENDING',0,0,UTC_TIMESTAMP(6),1
        FROM `${checkedScope.noticeRecipientReceiptTable}` receipt
        WHERE receipt.receipt_id=#{receiptId} AND receipt.recipient_user_id=#{checkedBinding.userId}
          AND BINARY receipt.event_key=BINARY #{checkedProof.eventKey}
          AND BINARY receipt.notice_type=BINARY #{noticeType}
          AND receipt.outcome='QUEUED'
        </script>
        """)
    int insertPeriodChannelTaskSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("proof") com.fms.period.AccountingPeriodCloseCoordinator.ResultProof proof, @Param("type") NoticeType type,
        @Param("receiptId") long receiptId, @Param("binding") WecomNoticeBindingService.Binding binding, @Param("digest") byte[] digest);

    static final String VOUCHER_RETURN_SUMMARY="您的凭证已被退回，请修改后重新提交。";
    String VOUCHER_RETURN_TARGET_PREFIX = "/vouchers?voucherId=";
    static String voucherReturnTarget(long voucherId) {
        if(voucherId<=0)throw new IllegalArgumentException("凭证通知目标无效");
        return VOUCHER_RETURN_TARGET_PREFIX + voucherId;
    }
    static byte[] voucherReturnDigest(long userId,long voucherId) {
        if(userId<=0)throw new IllegalArgumentException("凭证通知接收人无效");
        try{return MessageDigest.getInstance("SHA-256").digest(("VOUCHER_REVIEW_RETURNED\n"+userId+"\n"
            +VOUCHER_RETURN_SUMMARY+"\n"+voucherReturnTarget(voucherId)).getBytes(StandardCharsets.UTF_8));}
        catch(NoSuchAlgorithmException unavailable){throw new IllegalStateException("通知内容摘要算法不可用",unavailable);}
    }
    default int insertVoucherReturnTask(NoticeInternalWriteScope scope,
            com.fms.voucher.VoucherService.VoucherReviewReturnProof proof,long receiptId,WecomNoticeBindingService.Binding binding) {
        NoticeInternalPersistenceService.VoucherCandidate.requireSource(proof,scope);
        if(receiptId<=0 || binding==null || !Long.valueOf(binding.getUserId()).equals(proof.creatorUserId())
                || !("voucher:"+proof.voucherId()+":review-returned:"+proof.submissionVersion()).equals(binding.getEventKey()))throw new IllegalStateException("凭证通知渠道事实不符");
        binding.requireSource(scope);String target=voucherReturnTarget(proof.voucherId());
        byte[] digest=voucherReturnDigest(binding.getUserId(),proof.voucherId());
        return scope.executeSql(NoticeSqlOperation.DELIVERY_TASK_INSERT,()->insertVoucherReturnTaskSql(scope,proof,receiptId,binding,target,digest));
    }
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_TASK_INSERT)"/>
        <bind name="checkedProof" value="@com.fms.notice.NoticeInternalPersistenceService$VoucherCandidate@requireSource(proof, scope)"/>
        <bind name="checkedBinding" value="@com.fms.wecom.WecomNoticeBindingService$Binding@requireForSql(binding, scope)"/>
        INSERT INTO `${checkedScope.noticeChannelTaskTable}`
          (receipt_id,channel,application_ref,application_revision,source_identity_epoch,target_binding_ref,binding_revision,
           payload_ref,payload_summary,payload_target,payload_revision,payload_digest,state,attempt_no,fence,due_at,revision)
        SELECT receipt.receipt_id,'WECOM',#{checkedBinding.applicationRef,jdbcType=LONGVARBINARY},#{checkedBinding.applicationRevision},
               #{checkedBinding.sourceIdentityEpoch,jdbcType=BINARY},#{checkedBinding.targetRef,jdbcType=VARBINARY},
               #{checkedBinding.bindingRevision,jdbcType=VARBINARY},CAST(receipt.receipt_id AS CHAR),
               '您的凭证已被退回，请修改后重新提交。',#{target},1,#{digest,jdbcType=BINARY},'PENDING',0,0,UTC_TIMESTAMP(6),1
        FROM `${checkedScope.noticeRecipientReceiptTable}` receipt
        WHERE receipt.receipt_id=#{receiptId} AND receipt.recipient_user_id=#{checkedBinding.userId}
          AND BINARY receipt.event_key=BINARY CONCAT('voucher:',#{checkedProof.voucherId},':review-returned:',#{checkedProof.submissionVersion})
          AND BINARY receipt.notice_type=BINARY 'VOUCHER_REVIEW_RETURNED' AND receipt.outcome='QUEUED'
        </script>
        """)
    int insertVoucherReturnTaskSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("proof") com.fms.voucher.VoucherService.VoucherReviewReturnProof proof,@Param("receiptId") long receiptId,
        @Param("binding") WecomNoticeBindingService.Binding binding,@Param("target") String target,@Param("digest") byte[] digest);

    default int insertClosureTask(NoticeInternalWriteScope scope, NoticeInternalPersistenceService.ClosureEvent event,
            long receiptId, WecomNoticeBindingService.Binding binding) {
        event.require(scope);
        binding.requireSource(scope);
        if (receiptId <= 0 || !event.getEventKey().equals(binding.getEventKey())) throw new IllegalStateException("通知渠道事实不符");
        byte[] digest = event.payloadDigest(binding.getUserId());
        return scope.executeSql(NoticeSqlOperation.DELIVERY_TASK_INSERT,
            () -> insertClosureTaskSql(scope, event, receiptId, binding, digest));
    }

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@DELIVERY_TASK_INSERT)"/>
        <bind name="source" value="@com.fms.notice.NoticeInternalPersistenceService$ClosureEvent@requireForSql(event, scope)"/>
        <bind name="recipient" value="@com.fms.wecom.WecomNoticeBindingService$Binding@requireForSql(binding, scope)"/>
        INSERT INTO `${checked.noticeChannelTaskTable}`
          (receipt_id,channel,application_ref,application_revision,source_identity_epoch,target_binding_ref,binding_revision,
           payload_ref,payload_summary,payload_target,payload_revision,payload_digest,state,attempt_no,fence,due_at,revision)
        SELECT receipt.receipt_id,'WECOM',#{recipient.applicationRef,jdbcType=LONGVARBINARY},#{recipient.applicationRevision},
          #{recipient.sourceIdentityEpoch,jdbcType=BINARY},#{recipient.targetRef,jdbcType=VARBINARY},#{recipient.bindingRevision,jdbcType=VARBINARY},
          CAST(receipt.receipt_id AS CHAR),#{source.summary},#{source.target},1,#{digest,jdbcType=BINARY},'PENDING',0,0,UTC_TIMESTAMP(6),1
        FROM `${checked.noticeRecipientReceiptTable}` receipt
        WHERE receipt.receipt_id=#{receiptId} AND receipt.recipient_user_id=#{recipient.userId}
          AND BINARY receipt.event_key=BINARY #{source.eventKey} AND BINARY receipt.notice_type=BINARY #{source.noticeType}
          AND receipt.outcome='QUEUED'
        </script>
        """)
    int insertClosureTaskSql(@Param("scope") NoticeInternalWriteScope scope, @Param("event") NoticeInternalPersistenceService.ClosureEvent event,
        @Param("receiptId") long receiptId, @Param("binding") WecomNoticeBindingService.Binding binding, @Param("digest") byte[] digest);
    static String periodSummary(String type) {
        return switch (type) {
            case "CLOSING_COMPLETED" -> "会计期间结账已完成。";
            case "CLOSING_FAILED" -> "会计期间结账未完成，请检查当前有权处理的期间。";
            case "AGED_ASSET_REMINDER" -> "存在已提足折旧的资产仍在使用，建议核查资产状态。";
            default -> throw new IllegalArgumentException("结账通知类型不可用");
        };
    }

    static String periodTarget(String type) {
        return "AGED_ASSET_REMINDER".equals(type) ? "/fixed-assets?status=IN_USE&fullyDepreciated=true" : "/period";
    }

    static byte[] periodPayloadDigest(String type,long userId) {
        if (userId <= 0) throw new IllegalArgumentException("结账通知身份不可用");
        String payload = type + "\n" + userId + "\n" + periodSummary(type) + "\n" + periodTarget(type);
        try {return MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8));}
        catch(NoSuchAlgorithmException unavailable){throw new IllegalStateException("通知内容摘要算法不可用",unavailable);}
    }

    static byte[] passwordPayloadDigest(long userId) {
        if (userId <= 0) throw new IllegalArgumentException("通知接收人不可用");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String payload = "PASSWORD_EXPIRING\n" + userId
                + "\n您的登录密码将在 7 天后过期，请及时修改。\n/change-password";
            return digest.digest(payload.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("通知内容摘要算法不可用", unavailable);
        }
    }

    record Intent(Long intentId, String eventKey, String noticeType, Long ownerId, String sourceCode,
                  String sourceObjectRef,String resultRevision,String initiatorKind,Long initiatorId,
                  String sourceProofRef) { }
    record Receipt(Long receiptId, Long intentId, Long recipientUserId, String eventKey, String noticeType,
        Long noticeId, String outcome, String preferenceRevision, String reasonCode) { }
}
