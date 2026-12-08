package com.fms.notice;

import java.util.List;
import org.apache.ibatis.annotations.*;

/** 以同次本人路由及原通知收据读取来源，不作业务状态变更。 */
@Mapper
public interface NoticeCurrentSourceMapper {
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT CASE WHEN user_id=#{scope.userId} AND is_deleted=0 THEN 1 ELSE 0 END
        FROM `${scope.noticeTable}` WHERE notice_id=#{id}
        """)
    Integer status(@Param("scope") NoticeCurrentProjection.Scope scope, @Param("id") long id);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ResultMap("com.fms.notice.NoticeMapper.noticeRow")
    @Select("""
        SELECT notice_id,user_id,event_key,notice_type,title,content,target_path,is_read,read_at_iso,is_deleted,
               deleted_at_iso,occurred_at_iso FROM `${scope.noticeTable}`
        WHERE notice_id=#{id} AND user_id=#{scope.userId} AND is_deleted=0
        """)
    NoticeRow visible(@Param("scope") NoticeCurrentProjection.Scope scope, @Param("id") long id);

    record Source(long ownerId, String sourceCode, String objectRef, String revision, String proofRef,
            String outcome, String channelState, long intentId, Long initiatorId) { }
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT i.owner_id AS ownerId,i.source_code AS sourceCode,i.source_object_ref AS objectRef,i.result_revision AS revision,i.source_proof_ref AS proofRef,
               r.outcome,t.state AS channelState,i.intent_id AS intentId,i.initiator_id AS initiatorId
        FROM `${scope.noticeTable}_recipient_receipt` r
        JOIN `${scope.noticeTable}_event_intent` i ON i.intent_id=r.intent_id AND i.state='PERSISTED'
          AND BINARY i.event_key=BINARY r.event_key AND BINARY i.notice_type=BINARY r.notice_type
        LEFT JOIN `${scope.noticeTable}_channel_task` t ON t.receipt_id=r.receipt_id AND t.channel='WECOM'
        WHERE r.notice_id=#{notice.id} AND r.recipient_user_id=#{scope.userId}
          AND BINARY r.event_key=BINARY #{notice.eventKey} AND BINARY r.notice_type=BINARY #{notice.type}
        LIMIT 2
        """)
    List<Source> source(@Param("scope") NoticeCurrentProjection.Scope scope, @Param("notice") Notice notice);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select("SELECT id FROM tenant WHERE BINARY tenant_code=BINARY #{scope.tenantCode}")
    Long tenantId(@Param("scope") NoticeCurrentProjection.Scope scope);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select(InitializationNoticeSource.COMPLETED + " FROM `${scope.initializationConfigTable}` WHERE id=1")
    Integer initializationCompleted(@Param("scope") NoticeCurrentProjection.Scope scope, @Param("proof") InitializationNoticeSource proof);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select("SELECT password_changed_at_iso FROM platform_identity_user WHERE user_id=#{scope.userId} FOR SHARE")
    String passwordRevision(@Param("scope") NoticeCurrentProjection.Scope scope);

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id,status FROM `${scope.periodTable}` WHERE year=#{year} AND month=#{month} LIMIT 2 FOR SHARE
        """)
    List<Period> period(@Param("scope") NoticeCurrentProjection.Scope scope,@Param("year") int year,@Param("month") int month);
    record Period(String id,String status) { }

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT v.creator_user_id AS creator,v.status,v.submission_version AS submission,v.posted_at AS postedAt,v.ever_posted AS everPosted,
          CASE WHEN e.id IS NULL OR e.month IS NULL OR e.month NOT BETWEEN 1 AND 12 THEN NULL
            WHEN p.month < e.month THEN '停用' ELSE p.status END AS periodStatus
        FROM `${scope.voucherTable}` v LEFT JOIN `${scope.periodTable}` p ON BINARY p.id=BINARY v.period_id
        LEFT JOIN `${scope.periodEnabledTable}` en ON en.year=p.year
        LEFT JOIN `${scope.periodTable}` e ON e.id=en.period_id AND e.year=p.year
        WHERE v.voucher_id=#{id} LIMIT 2 FOR SHARE
        """)
    List<Voucher> voucher(@Param("scope") NoticeCurrentProjection.Scope scope,@Param("id") long id);
    record Voucher(Long creator, String status, Integer submission, String postedAt, Integer everPosted, String periodStatus) { }

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select("SELECT status,revision FROM cross_tenant_authorization WHERE id=#{id} AND target_tenant_id=#{owner} FOR SHARE")
    CrossAuthorization cross(@Param("id") long id,@Param("owner") long owner);
    record CrossAuthorization(String status, long revision) { }

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT c.result_state AS result,p.status,
            EXISTS(SELECT 1 FROM `${scope.noticeTable}_event_intent` n JOIN `${scope.closeCommandTable}` later
              ON later.command_id=UNHEX(n.source_proof_ref) WHERE n.intent_id>#{source.intentId}
              AND n.owner_id=#{source.ownerId} AND n.state='PERSISTED' AND n.notice_type='CLOSING_COMPLETED'
              AND n.source_code='PERIOD_CLOSED' AND BINARY n.source_object_ref=BINARY c.period_id
              AND later.period_id=c.period_id AND later.command_id!=c.command_id AND later.revision=2
              AND BINARY later.operation_kind=BINARY 'CLOSE'
              AND later.result_state='SUCCEEDED' AND later.completed_at IS NOT NULL) AS newer
        FROM `${scope.closeCommandTable}` c JOIN `${scope.periodTable}` p ON p.id=c.period_id
           AND c.period_year=p.year AND c.period_month=p.month
        WHERE c.command_id=UNHEX(#{source.proofRef}) AND BINARY c.period_id=BINARY #{source.objectRef}
           AND BINARY c.operation_kind=BINARY 'CLOSE' AND c.revision=2 AND c.completed_at IS NOT NULL FOR SHARE
        """)
    Close close(@Param("scope") NoticeCurrentProjection.Scope scope,@Param("source") Source source);
    record Close(String result,String status,boolean newer) { }

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @Select("SELECT EXISTS(SELECT 1 FROM `${scope.assetTable}` WHERE status='IN_USE' AND fully_depreciated=1)")
    boolean agedAssets(@Param("scope") NoticeCurrentProjection.Scope scope);
}
