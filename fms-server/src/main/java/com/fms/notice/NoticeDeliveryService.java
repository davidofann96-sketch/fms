package com.fms.notice;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fms.auth.PrimaryTransactionContexts;
import com.fms.auth.TenantUserFactsRow;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.NoticeInternalWriteScope;
import com.fms.tenant.TenantTableRouteService.NoticePublishSource;
import com.fms.wecom.WecomNoticeBindingService;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 固定密码提醒的领取、当前资格重核和一次性许可；渠道协议由既有企微适配另行提供。 */
@Service
public class NoticeDeliveryService {
    private static final Logger LOG=LoggerFactory.getLogger(NoticeDeliveryService.class);
    private static final Duration TIMEOUT=Duration.ofSeconds(30);
    private static final long MAX_PERMIT_DISPATCH_NANOS=TimeUnit.SECONDS.toNanos(4);
    private static final int MAX_RESULT_WRITE_ATTEMPTS = 3;
    private static final String SUMMARY="您的登录密码将在 7 天后过期，请及时修改。";
    private static final String TARGET="/change-password";
    private final DataSource source;private final SqlSessionTemplate sessions;private final PrimaryTransactionContexts contexts;
    private final TransactionTemplate transaction;private final TenantLifecycleWriteGuard lifecycle;
    private final TenantTableRouteService routes;private final NoticeDeliveryMapper delivery;
    private final NoticeRecipientMapper recipients;private final NoticeInternalMapper notices;
    private final WecomNoticeBindingService bindings;private final ObjectProvider<WecomChannel> channels;
    private final NoticeInternalPersistenceService recipientPolicy;
    private final Semaphore channelSlot=new Semaphore(1);
    private final ExecutorService sender=Executors.newSingleThreadExecutor(work -> {
        Thread thread=new Thread(work,"notice-wecom-delivery");thread.setDaemon(true);return thread;
    });

    public NoticeDeliveryService(DataSource source,PrimaryTransactionContexts contexts,PlatformTransactionManager manager,
            TenantLifecycleWriteGuard lifecycle,TenantTableRouteService routes,SqlSessionTemplate sessions,
            WecomNoticeBindingService bindings,ObjectProvider<WecomChannel> channels) {
        this(source,contexts,manager,lifecycle,routes,sessions,bindings,channels,null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public NoticeDeliveryService(DataSource source, PrimaryTransactionContexts contexts, PlatformTransactionManager manager,
            TenantLifecycleWriteGuard lifecycle, TenantTableRouteService routes, SqlSessionTemplate sessions,
            WecomNoticeBindingService bindings, ObjectProvider<WecomChannel> channels,
            NoticeInternalPersistenceService recipientPolicy, NoticeDeliveryMapper registeredDelivery,
            NoticeRecipientMapper registeredRecipients, NoticeInternalMapper registeredNotices) {
        // Spring先初始化三个Mapper Bean，查询代理仍从原主会话取得。
        this(source, contexts, manager, lifecycle, routes, sessions, bindings, channels, recipientPolicy);
    }

    public NoticeDeliveryService(DataSource source,PrimaryTransactionContexts contexts,PlatformTransactionManager manager,
            TenantLifecycleWriteGuard lifecycle,TenantTableRouteService routes,SqlSessionTemplate sessions,
            WecomNoticeBindingService bindings,ObjectProvider<WecomChannel> channels,NoticeInternalPersistenceService recipientPolicy) {
        this.source=source;this.sessions=sessions;this.contexts=contexts;this.lifecycle=lifecycle;this.routes=routes;
        this.recipientPolicy=recipientPolicy;
        this.delivery=sessions.getMapper(NoticeDeliveryMapper.class);this.recipients=sessions.getMapper(NoticeRecipientMapper.class);
        this.notices=sessions.getMapper(NoticeInternalMapper.class);this.bindings=bindings;this.channels=channels;
        this.transaction=new TransactionTemplate(manager);transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /** 固定调度器只有在真实渠道适配已装配时领取；没有适配时持久任务仍可被以后轮询。 */
    public void dispatch(NoticeDeliveryScheduler.TenantInvocation invocation) {
        if(invocation==null)throw invalid();invocation.requireCurrentInvocation();requireOutside();
        List<WecomChannel> available=channels.orderedStream().toList();
        if(available.isEmpty())return;if(available.size()!=1)throw invalid();
        WecomChannel channel=available.getFirst();
        for(int i=0;i<100;i++) {
            if (Thread.currentThread().isInterrupted() || !channelSlot.tryAcquire()) return;
            boolean submitted=false;Claim claim=null;
            try {
                ClaimSelection selection = contexts.execute(transaction, status -> claimDelivery(invocation));
                if (selection == null) return;
                if (selection.blocked()) continue;
                claim = selection.claim();
                Permit permit = committedSendPermit(invocation, claim);
                if(permit==null)continue;
                requireOutside();submitted=true;submit(channel,permit);
            } finally {
                if(claim!=null)claim.close();
                if(!submitted)channelSlot.release();
            }
        }
    }

    private record ClaimSelection(Claim claim, boolean blocked) { }

    private ClaimSelection claimDelivery(NoticeDeliveryScheduler.TenantInvocation invocation) {
        invocation.requireCurrentInvocation();NoticeDeliveryRecoveryService.requireSession(source,sessions,false);
        try(var prepared=bindings.prepareDelivery(invocation)) {
            if(prepared==null)return null;
            lifecycle.lockForExclusiveEnabledTenant(invocation.tenantCode());
            try(var scope=routes.currentNoticeDeliveryRecoveryWrite(invocation);var window=prepared.openForClaim(scope)) {
                String channelBlock = prepared.blockReason();
                if (window == null && channelBlock == null) return null;
                var rows=delivery.claimCandidate(scope);if(rows==null || rows.size()>1)throw invalid();
                if(rows.isEmpty())return null;var task=rows.getFirst();
                String problem=candidateProblem(task, invocation.tenantCode());
                if (problem == null) problem = channelBlock;
                if (problem != null) {
                    if (delivery.blockPending(scope, task, problem) != 1) throw invalid();
                    return new ClaimSelection(null, true);
                }
                byte[] worker=uuidBytes(UUID.randomUUID()),claimRevision=window.revision();
                if(delivery.insertAttempt(scope,task,worker,claimRevision)!=1)throw invalid();
                var ids=delivery.attemptId(scope,task);
                if(ids==null || ids.size()!=1 || ids.getFirst()==null || ids.getFirst()<=0)throw invalid();
                if(delivery.claimTask(scope,task,ids.getFirst(),worker)!=1)throw invalid();
                return new ClaimSelection(new Claim(invocation, task, ids.getFirst(), worker, claimRevision), false);
            }
        }
    }

    private Permit committedSendPermit(NoticeDeliveryScheduler.TenantInvocation invocation, Claim claim) {
        long startedNanos = System.nanoTime();
        var committed = new AtomicBoolean();
        Permit permit = contexts.execute(transaction, status -> {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) {
                    committed.set(status == STATUS_COMMITTED);
                }
            });
            return issueSendPermit(invocation, claim, startedNanos);
        });
        if (permit != null && !committed.get()) throw invalid();
        return permit;
    }

    private Permit issueSendPermit(NoticeDeliveryScheduler.TenantInvocation invocation,Claim claim,long permitStarted) {
        claim.requireInvocation(invocation);NoticeDeliveryRecoveryService.requireSession(source,sessions,false);
        try(var prepared=bindings.prepareDelivery(invocation)) {
            lifecycle.lockForExclusiveEnabledTenant(invocation.tenantCode());
            try(var scope=routes.currentNoticeDeliveryRecoveryWrite(invocation)) {
                claim.requireForScope(invocation,scope);
                try (var snapshot = prepared == null ? null : prepared.open(scope, claim)) {
                    if (snapshot == null) {
                        String reason = prepared == null ? null : prepared.blockReason();
                        // 绑定不可核时仍可依据本人已关闭的偏好终止原尝试。
                        if (reason == null && !deliveryPreferenceEnabled(scope, claim)) reason = "PREFERENCE_DISABLED";
                        if (reason != null) block(scope, claim, reason);
                        return null;
                    }
                    boolean password="PASSWORD_EXPIRING".equals(claim.task.noticeType());
                    boolean voucherPosted = "VOUCHER_POSTED".equals(claim.task.noticeType());
                    boolean voucher = voucherPosted || "VOUCHER_REVIEW_RETURNED".equals(claim.task.noticeType());
                    boolean pendingVoucher = "VOUCHER_PENDING_REVIEW".equals(claim.task.noticeType());
                    boolean closingReminder = "CLOSING_REMINDER".equals(claim.task.noticeType());
                    boolean depreciationReminder = "DEPRECIATION_PENDING".equals(claim.task.noticeType());
                    NoticeClosure crossAuthorization = crossAuthorizationType(claim.task.noticeType());
                    boolean initialization = NoticeClosure.TENANT_INITIALIZATION_COMPLETED.name().equals(claim.task.noticeType());
                    boolean period = !password && !voucher && !pendingVoucher && !closingReminder && !depreciationReminder && crossAuthorization == null && !initialization;
                    NoticeDeliveryMapper.PendingVoucherSource pendingSource = null;
                    if (initialization && (!Long.toString(claim.tenantId).equals(claim.task.sourceObjectRef())
                            || !Integer.valueOf(1).equals(delivery.lockInitializationCompleted(scope, claim)))) {
                        block(scope, claim, "SOURCE_UNPROVEN");
                        return null;
                    }
                    if (pendingVoucher) {
                        var sources = delivery.lockPendingVoucherSource(scope, claim);
                        if (sources == null || sources.size() > 1) throw invalid();
                        pendingSource = sources.isEmpty() ? null : sources.getFirst();
                        if (pendingSource == null || pendingSource.status() == null
                            || !NoticeInternalPersistenceService.knownPeriodStatus(pendingSource.periodStatus())
                            || pendingSource.submissionVersion() == null || pendingSource.submissionVersion() <= 0
                            || !binaryFlag(pendingSource.everPosted())
                            || (pendingSource.creatorUserId() != null && pendingSource.creatorUserId() <= 0)) {
                            block(scope, claim, "SOURCE_UNPROVEN");
                            return null;
                        }
                        if (!"待复核".equals(pendingSource.status()) || pendingSource.everPosted() != 0
                            || !pendingSource.submissionVersion().toString().equals(claim.task.resultRevision())
                            || !List.of("进行中", "已结转").contains(pendingSource.periodStatus())) {
                            block(scope, claim, "SOURCE_NO_LONGER_APPLICABLE");
                            return null;
                        }
                    }
                    if (closingReminder) {
                        var statuses = delivery.lockClosingReminderStatuses(scope, claim);
                        if (statuses == null || statuses.size() != 1
                            || !NoticeInternalPersistenceService.knownPeriodStatus(statuses.getFirst())) {
                            block(scope, claim, "SOURCE_UNPROVEN");
                            return null;
                        }
                        if (!NoticeInternalPersistenceService.closingReminderIsDue(claim.closingReminderPeriod())
                            || !NoticeInternalPersistenceService.closingReminderIsOpen(statuses)) {
                            block(scope, claim, "SOURCE_NO_LONGER_APPLICABLE");
                            return null;
                        }
                    }
                    if (depreciationReminder) {
                        if (recipientPolicy == null) throw invalid();
                        if (!recipientPolicy.depreciationReminderStillApplicable(scope, claim)) {
                            block(scope, claim, "SOURCE_NO_LONGER_APPLICABLE");
                            return null;
                        }
                    }
                    if (crossAuthorization != null) {
                        String problem = crossAuthorizationSourceProblem(scope, claim, crossAuthorization);
                        if (problem != null) {
                            block(scope, claim, problem);
                            return null;
                        }
                    }
                    if(voucher) {
                        var sourceRows=delivery.lockVoucherSource(scope,claim);
                        if(sourceRows==null || sourceRows.size()>1)throw invalid();
                        if(sourceRows.isEmpty()){block(scope,claim,"SOURCE_UNPROVEN");return null;}
                        var source=sourceRows.getFirst();
                        if(source==null || source.creatorUserId()==null || !Long.valueOf(claim.recipientUserId()).equals(source.creatorUserId())
                                || source.submissionVersion()==null){block(scope,claim,"SOURCE_UNPROVEN");return null;}
                        boolean currentResult = voucherPosted
                            ? "已记账".equals(source.status()) && Integer.valueOf(1).equals(source.everPosted())
                                && claim.task.resultRevision().equals(source.postedAt())
                            : "草稿".equals(source.status()) && Integer.toString(source.submissionVersion()).equals(claim.task.resultRevision());
                        if (!currentResult) {
                            block(scope,claim,"SOURCE_NO_LONGER_APPLICABLE");return null;
                        }
                    }
                    if(period) {
                        var sourceRows=delivery.lockPeriodSource(scope,claim);
                        if(sourceRows==null || sourceRows.size()>1)throw invalid();
                        if(sourceRows.isEmpty()) {block(scope,claim,"SOURCE_UNPROVEN");return null;}
                        var source=sourceRows.getFirst();
                        String expected = "CLOSING_FAILED".equals(claim.task.noticeType()) ? "FAILED" : "SUCCEEDED";
                        if (source == null || !expected.equals(source.resultState())
                            || !NoticeInternalPersistenceService.knownPeriodStatus(source.periodStatus())
                            || !binaryFlag(source.newerCloseExists())) {
                            block(scope,claim,"SOURCE_UNPROVEN");return null;
                        }
                        // 同期结账结果的通知意图由源事务串行写入，以更晚的真实成功判断旧结果是否仍适用。
                        if (source.newerCloseExists() == 1 || ("SUCCEEDED".equals(expected) != "已结账".equals(source.periodStatus()))) {
                            block(scope,claim,"SOURCE_NO_LONGER_APPLICABLE");return null;
                        }
                        if (claim.isAgedAssetReminder()) {
                            Integer agedAssetPresent = source.agedAssetPresent();
                            if (!binaryFlag(agedAssetPresent)) {
                                block(scope, claim, "SOURCE_UNPROVEN");
                                return null;
                            }
                            if (agedAssetPresent == 0) {
                                block(scope, claim, "SOURCE_NO_LONGER_APPLICABLE");
                                return null;
                            }
                        }
                    }
                    var employees=recipients.lockDeliveryEmployee(scope,claim,snapshot);
                    if(employees==null || employees.size()>1)throw invalid();
                    if(employees.isEmpty()) {block(scope,claim,"TARGET_BINDING_CHANGED");return null;}
                    if(!snapshot.qualify(employees.getFirst())) {block(scope,claim,"SOURCE_UNPROVEN");return null;}
                    var identity=recipients.lockPasswordExpirationIdentity(claim.recipientUserId());
                    if(identity==null || identity.size()>1)throw invalid();
                    if(identity.isEmpty()){block(scope,claim,"RECIPIENT_INELIGIBLE");return null;}
                    if(!Long.valueOf(claim.recipientUserId()).equals(identity.getFirst()))throw invalid();
                    if(password) {
                        var subjects=recipients.findPasswordExpirationSubject(claim.recipientUserId());
                        if(subjects==null || subjects.size()!=1)throw invalid();
                        var subject=subjects.getFirst();
                        if(subject==null || !Integer.valueOf(1).equals(subject.verified())
                                || !Long.valueOf(claim.recipientUserId()).equals(subject.userId()) || subject.passwordChangedAt()==null)throw invalid();
                        if(!claim.task.resultRevision().equals(subject.passwordChangedAt())) {
                            block(scope,claim,"SOURCE_NO_LONGER_APPLICABLE");return null;
                        }
                        LocalDate expiresOn;
                        try {
                            expiresOn = PasswordExpirationReminderScheduler.expiryDate(subject.passwordChangedAt());
                        } catch (java.time.DateTimeException badSource) {
                            block(scope,claim,"SOURCE_UNPROVEN");return null;
                        }
                        if (!claim.task.eventKey().equals(PasswordExpirationReminderScheduler.eventKey(subject.userId(), expiresOn))) {
                            block(scope,claim,"SOURCE_UNPROVEN");return null;
                        }
                        if (!expiresOn.minusDays(PasswordExpirationReminderScheduler.REMINDER_LEAD_DAYS)
                                .equals(LocalDate.now(ZoneId.of("Asia/Shanghai")))) {
                            block(scope,claim,"SOURCE_NO_LONGER_APPLICABLE");return null;
                        }
                    }
                    var members=recipients.findMemberFacts(scope,claim.recipientUserId());
                    if(members==null || members.size()>1)throw invalid();
                    if(members.isEmpty()) {block(scope,claim,"SOURCE_UNPROVEN");return null;}
                    if(!eligible(members.getFirst(),claim.recipientUserId())) {block(scope,claim,"RECIPIENT_INELIGIBLE");return null;}
                    if (pendingSource != null) {
                        if (recipientPolicy == null) throw invalid();
                        var eligibility = recipientPolicy.pendingVoucherDeliveryEligible(scope, claim, members.getFirst(),
                            pendingSource.creatorUserId());
                        if (eligibility != NoticeInternalPersistenceService.PeriodEligibility.ELIGIBLE) {
                            block(scope, claim, eligibility == NoticeInternalPersistenceService.PeriodEligibility.UNPROVEN
                                ? "SOURCE_UNPROVEN" : "RECIPIENT_INELIGIBLE");
                            return null;
                        }
                    }
                    if(period || closingReminder) {
                        if(recipientPolicy==null)throw invalid();
                        var eligibility = closingReminder
                            ? recipientPolicy.closingReminderDeliveryEligible(scope, claim, members.getFirst())
                            : recipientPolicy.periodDeliveryEligible(scope, claim, members.getFirst(), NoticeType.valueOf(claim.task.noticeType()));
                        if(eligibility!=NoticeInternalPersistenceService.PeriodEligibility.ELIGIBLE) {
                            block(scope,claim,eligibility==NoticeInternalPersistenceService.PeriodEligibility.UNPROVEN
                                ?"SOURCE_UNPROVEN":"RECIPIENT_INELIGIBLE");return null;
                        }
                    }
                    if (depreciationReminder) {
                        var eligibility = recipientPolicy.depreciationReminderDeliveryEligible(scope, claim, members.getFirst());
                        if (eligibility != NoticeInternalPersistenceService.PeriodEligibility.ELIGIBLE) {
                            block(scope, claim, eligibility == NoticeInternalPersistenceService.PeriodEligibility.UNPROVEN
                                ? "SOURCE_UNPROVEN" : "RECIPIENT_INELIGIBLE");
                            return null;
                        }
                    }
                    if(voucher) {
                        if(recipientPolicy==null)throw invalid();
                        var eligibility=recipientPolicy.voucherDeliveryEligible(scope,claim,members.getFirst());
                        if(eligibility!=NoticeInternalPersistenceService.PeriodEligibility.ELIGIBLE) {
                            block(scope,claim,eligibility==NoticeInternalPersistenceService.PeriodEligibility.UNPROVEN
                                ?"SOURCE_UNPROVEN":"RECIPIENT_INELIGIBLE");return null;
                        }
                    }
                    if (crossAuthorization != null || initialization) {
                        if (recipientPolicy == null) throw invalid();
                        var eligibility = initialization
                            ? recipientPolicy.initializationDeliveryEligible(scope, claim, members.getFirst())
                            : recipientPolicy.crossAuthorizationDeliveryEligible(scope, claim, members.getFirst());
                        if (eligibility != NoticeInternalPersistenceService.PeriodEligibility.ELIGIBLE) {
                            block(scope, claim, eligibility == NoticeInternalPersistenceService.PeriodEligibility.UNPROVEN
                                ? "SOURCE_UNPROVEN" : "RECIPIENT_INELIGIBLE");
                            return null;
                        }
                    }
                    if (!deliveryPreferenceEnabled(scope, claim)) {
                        block(scope, claim, "PREFERENCE_DISABLED");
                        return null;
                    }
                    byte[] permit=uuidBytes(UUID.randomUUID());
                    if(delivery.permitAttempt(scope,claim,permit)!=1 || delivery.permitTask(scope,claim,permit)!=1)throw invalid();
                    var employee=employees.getFirst();String externalUser=employee.wxUserId();
                    if(externalUser==null || externalUser.isBlank() || externalUser.codePointCount(0,externalUser.length())>128
                            || !StandardCharsets.UTF_8.newEncoder().canEncode(externalUser))throw invalid();
                    var data=new ClaimData(claim.tenantId,claim.tenantCode,claim.task,claim.attemptId,claim.worker,claim.claimRevision);
                    var outbound=new Outbound(externalUser,claim.applicationRef(),claim.applicationRevision(),
                        claim.sourceIdentityEpoch(),claim.task.payloadSummary(),claim.task.payloadTarget(),permit);
                    return new Permit(data,permit,outbound,permitStarted);
                }
            }
        }
    }

    private boolean deliveryPreferenceEnabled(NoticeInternalWriteScope scope, Claim claim) {
        long userId = claim.recipientUserId();
        var channelRows = notices.findChannelPreference(scope, userId);
        if (channelRows == null || channelRows.size() > 1) throw invalid();
        var channels = channelRows.isEmpty() ? NoticeChannelPreference.defaults() : channelRows.getFirst().toPreference(userId);
        if (!channels.wecomEnabled()) return false;
        String type = claim.task.noticeType();
        var preferences = notices.findSavedPreference(scope, userId, type);
        if (preferences == null || preferences.size() > 1) throw invalid();
        if (preferences.isEmpty()) return NoticePreference.defaultWecomEnabled(NoticeType.valueOf(type));
        var preference = preferences.getFirst();
        if (!binaryFlag(preference.inAppEnabled()) || !binaryFlag(preference.wecomEnabled())) throw invalid();
        return preference.wecomEnabled() == 1;
    }

    private String crossAuthorizationSourceProblem(NoticeInternalWriteScope scope, Claim claim, NoticeClosure type) {
        var rows = delivery.lockCrossAuthorizationSource(scope, claim);
        if (rows == null || rows.size() > 1) throw invalid();
        if (rows.isEmpty()) return "SOURCE_UNPROVEN";
        var current = rows.getFirst();
        if (current == null || current.revision() == null || current.revision() <= 0
            || current.status() == null || !java.util.Set.of("ACTIVE", "REVOKED", "EXPIRED").contains(current.status())) {
            return "SOURCE_UNPROVEN";
        }
        String expectedStatus = type == NoticeClosure.CROSS_AUTHORIZATION_EXPIRED ? "EXPIRED" : "REVOKED";
        return expectedStatus.equals(current.status()) && current.revision().toString().equals(claim.task.resultRevision())
            ? null : "SOURCE_NO_LONGER_APPLICABLE";
    }

    private static NoticeClosure crossAuthorizationType(String noticeType) {
        var closure = NoticeClosure.of(noticeType);
        return closure != null && closure.source == NoticePublishSource.CROSS_AUTHORIZATION ? closure : null;
    }

    private static boolean eligible(NoticeRecipientMapper.RecipientFacts facts,long userId) {
        if(facts==null || !Long.valueOf(userId).equals(facts.userId())
                || !binaryFlag(facts.enabled()) || !binaryFlag(facts.deleted())
                || !binaryFlag(facts.membershipEnabled()) || !binaryFlag(facts.membershipDeleted())
                || TenantUserFactsRow.parseStringArrayStrict(facts.roleCodes())==null)throw invalid();
        return facts.enabled()==1 && facts.deleted()==0 && facts.membershipEnabled()==1 && facts.membershipDeleted()==0;
    }
    private static boolean binaryFlag(Integer value){return Integer.valueOf(0).equals(value) || Integer.valueOf(1).equals(value);}
    private void block(NoticeInternalWriteScope scope,Claim claim,String reason) {
        if(!List.of("CHANNEL_UNAVAILABLE","MODULE_DISABLED","APP_DISABLED","SOURCE_UNPROVEN","SOURCE_NO_LONGER_APPLICABLE",
                "RECIPIENT_INELIGIBLE","PREFERENCE_DISABLED","TARGET_BINDING_CHANGED").contains(reason))throw invalid();
        if(delivery.blockClaim(scope,claim,reason)!=1)throw invalid();
    }

    private void submit(WecomChannel channel,Permit permit) {
        requireOutside();var entered=new AtomicBoolean(false);
        java.util.concurrent.Future<?> future;
        try {future=sender.submit(() -> {
            if(!entered.compareAndSet(false,true))return;
            Outcome result=Outcome.UNKNOWN;
            try {
                if(System.nanoTime()-permit.startedNanos>=MAX_PERMIT_DISPATCH_NANOS)result=Outcome.NOT_SENT_RETRYABLE;
                else {Outcome actual=channel.send(permit.outbound,TIMEOUT);if(actual!=null)result=actual;}
            } catch(Exception failure){result=Outcome.UNKNOWN;}
            finally {
                try {try {recordResult(permit,result);} catch(RuntimeException failure){LOG.warn("通知渠道结果记录未完成");}}
                finally {channelSlot.release();}
            }
        });} catch(RuntimeException rejected){
            try {recordResult(permit,Outcome.NOT_SENT_RETRYABLE);}finally {channelSlot.release();}
            throw rejected;
        }
        try {future.get(TIMEOUT.toMillis(),TimeUnit.MILLISECONDS);}
        catch(TimeoutException timeout) {
            recordEndedWait(permit, future, entered);
        } catch(InterruptedException interrupted) {
            try {recordEndedWait(permit, future, entered);}
            finally {Thread.currentThread().interrupt();}
        } catch(java.util.concurrent.ExecutionException failure) {
            recordResult(permit,Outcome.UNKNOWN);
        }
    }

    private void recordEndedWait(Permit permit, java.util.concurrent.Future<?> future, AtomicBoolean entered) {
        if (entered.compareAndSet(false, true)) {
            future.cancel(false);
            try {recordResult(permit, Outcome.NOT_SENT_RETRYABLE);}
            finally {channelSlot.release();}
            return;
        }
        // 渠道调用可能已返回，保留投递线程完成原许可结果的机会。
        recordResult(permit, Outcome.UNKNOWN);
    }

    private void recordResult(Permit permit, Outcome outcome) {
        if (permit == null || permit.permit.length != 16 || outcome == null) throw invalid();
        // 重试范围是本次许可的同一条结果写入，渠道调用在此范围之外。
        for (int attempt = 1; ; attempt++) {
            requireOutside();
            var completion = new AtomicInteger(-1);
            try {
                persistResult(permit, outcome, completion);
                requireOutside();
                if (completion.get() != TransactionSynchronization.STATUS_COMMITTED) throw invalid();
                return;
            } catch (TransientDataAccessException retryable) {
                if (completion.get() != TransactionSynchronization.STATUS_ROLLED_BACK
                    || attempt == MAX_RESULT_WRITE_ATTEMPTS || Thread.currentThread().isInterrupted()) throw retryable;
            }
        }
    }

    private void persistResult(Permit permit, Outcome outcome, AtomicInteger completion) {
        var invocation = NoticeDeliveryScheduler.resultInvocation(new ResultObservation(permit.data));
        try (var claim = permit.data.bind(invocation)) {
            contexts.execute(transaction, status -> {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCompletion(int status) { completion.set(status); }
                });
                NoticeDeliveryRecoveryService.requireSession(source, sessions, false);
                lifecycle.lockForNoticeDeliveryObservation(invocation);
                try (var scope = routes.currentNoticeDeliveryRecoveryWrite(invocation)) {
                    claim.requireForScope(invocation, scope);
                    if (delivery.recordObservation(scope, claim, permit.permit, outcome.name()) != 1) throw invalid();
                    int changed = delivery.applyObservation(scope, claim, permit.permit, outcome.name());
                    if (changed < 0 || changed > 1) throw invalid();
                }
                return null;
            });
        } finally {
            invocation.finishResult();
        }
    }

    private static String candidateProblem(NoticeDeliveryMapper.PendingTask task, String tenantCode) {
        if(task==null || task.taskId()==null || task.taskId()<=0 || task.attemptNo()==null || task.attemptNo()<0
                || task.fence()==null || task.fence()<0 || task.revision()==null || task.revision()<=0
                || task.revision()==Long.MAX_VALUE)throw invalid();
        if (task.attemptNo() >= NoticeDeliveryMapper.MAX_DELIVERY_ATTEMPTS) return "RETRY_EXHAUSTED";
        if(task.fence()==Long.MAX_VALUE || task.revision()>=Long.MAX_VALUE-1)return "SOURCE_UNPROVEN";
        if(task.receiptId()==null || task.receiptId()<=0 || task.recipientUserId()==null || task.recipientUserId()<=0
                || task.eventKey()==null || task.eventKey().isBlank() || task.resultRevision()==null || task.resultRevision().isBlank()
                || task.applicationRef()==null || task.applicationRef().length==0 || task.applicationRef().length>8192
                || task.applicationRevision()==null || task.applicationRevision()<=0
                || task.sourceIdentityEpoch()==null || task.sourceIdentityEpoch().length!=16
                || Arrays.equals(task.sourceIdentityEpoch(),new byte[16]) || task.targetBindingRef()==null
                || task.targetBindingRef().length!=8 || ByteBuffer.wrap(task.targetBindingRef()).getLong()<=0
                || task.bindingRevision()==null || task.bindingRevision().length!=49 || task.bindingRevision()[0]!=1)return "SOURCE_UNPROVEN";
        boolean password="PASSWORD_EXPIRING".equals(task.noticeType());
        boolean successfulClose = "CLOSING_COMPLETED".equals(task.noticeType()) || "AGED_ASSET_REMINDER".equals(task.noticeType());
        boolean failed = "CLOSING_FAILED".equals(task.noticeType());
        boolean voucher="VOUCHER_REVIEW_RETURNED".equals(task.noticeType());
        NoticeClosure fixedEvent = voucher ? null : NoticeClosure.of(task.noticeType());
        if (fixedEvent == NoticeClosure.WECOM_BINDING_PENDING_REVIEW) return "SOURCE_UNPROVEN";
        long sourceObject = 0;
        if(password) {
            if(!"PASSWORD_EXPIRATION".equals(task.sourceCode()) || !"SYSTEM".equals(task.initiatorKind()) || task.initiatorId()!=null
                    || !Long.toString(task.recipientUserId()).equals(task.sourceObjectRef()))return "SOURCE_UNPROVEN";
        } else if(voucher) {
            long voucherId;int submission;
            try {voucherId=Long.parseLong(task.sourceObjectRef());submission=Integer.parseInt(task.resultRevision());}
            catch(RuntimeException malformed){return "SOURCE_UNPROVEN";}
            if(voucherId<=0 || submission<0 || !Long.toString(voucherId).equals(task.sourceObjectRef())
                    || !Integer.toString(submission).equals(task.resultRevision()) || !"VOUCHER".equals(task.sourceCode())
                    || !"USER".equals(task.initiatorKind()) || task.initiatorId()==null || task.initiatorId()<=0
                    || !("voucher:"+voucherId+":review-returned:"+submission).equals(task.eventKey()))return "SOURCE_UNPROVEN";
        } else if (fixedEvent == NoticeClosure.TENANT_INITIALIZATION_COMPLETED) {
            try {
                sourceObject = Long.parseLong(task.sourceObjectRef());
            } catch (NumberFormatException invalid) {
                return "SOURCE_UNPROVEN";
            }
            if (sourceObject <= 0 || !Long.toString(sourceObject).equals(task.sourceObjectRef())
                    || !fixedEvent.source.name().equals(task.sourceCode()) || !"USER".equals(task.initiatorKind())
                    || !InitializationNoticeSource.valid(task.initiatorId(), task.sourceProofRef(), task.resultRevision())
                    || !fixedEvent.eventKey(tenantCode, sourceObject, task.resultRevision()).equals(task.eventKey())) return "SOURCE_UNPROVEN";
        } else if (fixedEvent == NoticeClosure.VOUCHER_POSTED) {
            try {
                sourceObject = Long.parseLong(task.sourceObjectRef());
                String timestamp = LocalDateTime.parse(task.resultRevision()).toString();
                if (sourceObject <= 0 || !Long.toString(sourceObject).equals(task.sourceObjectRef())
                    || !timestamp.equals(task.resultRevision()) || !fixedEvent.source.name().equals(task.sourceCode())
                    || !"USER".equals(task.initiatorKind()) || task.initiatorId() == null || task.initiatorId() <= 0
                    || !fixedEvent.eventKey(tenantCode, sourceObject, timestamp).equals(task.eventKey())) return "SOURCE_UNPROVEN";
            } catch (IllegalArgumentException | java.time.format.DateTimeParseException invalid) {
                return "SOURCE_UNPROVEN";
            }
        } else if (fixedEvent != null) {
            long revision;
            String eventKey;
            try {
                sourceObject = Long.parseLong(task.sourceObjectRef());
                revision = Long.parseLong(task.resultRevision());
                if (fixedEvent.monthlyReminder()) NoticeClosure.reminderPeriod(sourceObject);
                eventKey = fixedEvent.eventKey(tenantCode, sourceObject, task.resultRevision());
            } catch (IllegalArgumentException invalid) {
                return "SOURCE_UNPROVEN";
            }
            boolean validInitiator = fixedEvent.systemInitiated()
                ? "SYSTEM".equals(task.initiatorKind()) && task.initiatorId() == null
                : "USER".equals(task.initiatorKind()) && task.initiatorId() != null && task.initiatorId() > 0;
            if (fixedEvent == NoticeClosure.VOUCHER_PENDING_REVIEW && task.sourceProofRef() != null) {
                String prefix = "external-request-event:";
                if (!task.sourceProofRef().startsWith(prefix)) return "SOURCE_UNPROVEN";
                String eventId = task.sourceProofRef().substring(prefix.length());
                try {
                    long externalEvent = Long.parseLong(eventId);
                    if (externalEvent <= 0 || !Long.toString(externalEvent).equals(eventId)) return "SOURCE_UNPROVEN";
                } catch (NumberFormatException invalid) {
                    return "SOURCE_UNPROVEN";
                }
                validInitiator = validInitiator || ("EXTERNAL_API".equals(task.initiatorKind()) && task.initiatorId() == null)
                    || ("PLATFORM_USER".equals(task.initiatorKind()) && task.initiatorId() != null && task.initiatorId() > 0);
            }
            if (sourceObject <= 0 || revision <= 0 || !Long.toString(sourceObject).equals(task.sourceObjectRef())
                || !Long.toString(revision).equals(task.resultRevision()) || !fixedEvent.source.name().equals(task.sourceCode())
                || (fixedEvent.monthlyReminder() && revision != 1)
                || (fixedEvent == NoticeClosure.VOUCHER_PENDING_REVIEW && revision > Integer.MAX_VALUE)
                || !validInitiator || !eventKey.equals(task.eventKey())) {
                return "SOURCE_UNPROVEN";
            }
        } else {
            if(!(successfulClose || failed) || !(successfulClose?"PERIOD_CLOSED":"PERIOD_CLOSE_FAILED").equals(task.sourceCode())
                    || !"USER".equals(task.initiatorKind()) || task.initiatorId()==null || task.initiatorId()<=0
                    || task.sourceObjectRef()==null || task.sourceObjectRef().isBlank()
                    || !StandardCharsets.UTF_8.newEncoder().canEncode(task.sourceObjectRef())
                    || task.sourceObjectRef().getBytes(StandardCharsets.UTF_8).length>256
                    || !task.resultRevision().matches("[a-f0-9]{32}")
                    || !task.resultRevision().equals(task.sourceProofRef())
                    || !(successfulClose?"closing-completed:":"closing-failed:").concat(task.resultRevision()).equals(task.eventKey()))return "SOURCE_UNPROVEN";
        }
        String summary=fixedEvent != null ? fixedEvent.summary
            : password?SUMMARY:voucher?NoticeReliableMapper.VOUCHER_RETURN_SUMMARY
            : NoticeReliableMapper.periodSummary(task.noticeType());
        String target=fixedEvent != null ? fixedEvent.target(sourceObject)
            : password?TARGET:voucher?NoticeReliableMapper.voucherReturnTarget(Long.parseLong(task.sourceObjectRef()))
            : NoticeReliableMapper.periodTarget(task.noticeType());
        byte[] digest=fixedEvent != null ? fixedEvent.payloadDigest(task.recipientUserId(), sourceObject)
            : password?NoticeReliableMapper.passwordPayloadDigest(task.recipientUserId())
            :voucher?NoticeReliableMapper.voucherReturnDigest(task.recipientUserId(),Long.parseLong(task.sourceObjectRef()))
            :NoticeReliableMapper.periodPayloadDigest(task.noticeType(),task.recipientUserId());
        if(!Long.toString(task.receiptId()).equals(task.payloadRef()) || !summary.equals(task.payloadSummary())
                || !target.equals(task.payloadTarget()) || !Long.valueOf(1).equals(task.payloadRevision())
                || !Arrays.equals(digest,task.payloadDigest()))return "PAYLOAD_FORBIDDEN";
        return null;
    }
    private void requireOutside() {
        if(TransactionSynchronizationManager.isActualTransactionActive() || TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.hasResource(source))throw invalid();
    }
    private static byte[] uuidBytes(UUID value){return ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array();}
    private static TenantLifecycleFenceException invalid(){return new TenantLifecycleFenceException("通知投递来源、状态或事务不可核");}

    /** 由后续真实渠道适配实现；必须禁用隐式重试并遵守所给总期限。 */
    public interface WecomChannel { Outcome send(Outbound outbound,Duration deadline) throws Exception; }
    public enum Outcome { ACCEPTED, NOT_SENT_RETRYABLE, FAILED, UNKNOWN }
    @JsonIgnoreType
    public static final class Outbound {
        private final String externalUser,summary,target;private final byte[] application,sourceEpoch,permit;
        private final long applicationRevision;
        private Outbound(String externalUser,byte[] application,long applicationRevision,byte[] sourceEpoch,
                String summary,String target,byte[] permit) {
            this.externalUser=externalUser;this.application=application.clone();this.sourceEpoch=sourceEpoch.clone();
            this.applicationRevision=applicationRevision;
            this.summary=summary;this.target=target;this.permit=permit.clone();
        }
        public String externalUser(){return externalUser;}public byte[] applicationReference(){return application.clone();}
        public long applicationRevision(){return applicationRevision;}
        public byte[] sourceIdentityEpoch(){return sourceEpoch.clone();}public String summary(){return summary;}
        public String target(){return target;}public byte[] sendPermit(){return permit.clone();}
        @Override public String toString(){return "Outbound[受控通知渠道调用]";}
    }
    @JsonIgnoreType
    public static final class Claim implements AutoCloseable {
        private final NoticeDeliveryScheduler.TenantInvocation invocation;private final NoticeDeliveryMapper.PendingTask task;
        private final long attemptId,tenantId;private final String tenantCode;private final byte[] worker,claimRevision;
        private final Thread owner=Thread.currentThread();private boolean active=true;
        private Claim(NoticeDeliveryScheduler.TenantInvocation invocation,NoticeDeliveryMapper.PendingTask task,long attemptId,byte[] worker,byte[] claimRevision) {
            this.invocation=invocation;this.task=task;this.attemptId=attemptId;this.worker=worker.clone();this.claimRevision=claimRevision.clone();
            this.tenantId=invocation.tenantId();this.tenantCode=invocation.tenantCode();
            if (candidateProblem(task, tenantCode) != null) throw invalid();
            if(attemptId<=0 || worker.length!=16 || claimRevision.length!=49 || claimRevision[0]!=1)throw invalid();
        }
        private void requireCurrent(){if(!active || owner!=Thread.currentThread())throw invalid();invocation.requireCurrentInvocation();}
        private void requireInvocation(NoticeDeliveryScheduler.TenantInvocation expected){requireCurrent();if(expected!=invocation)throw invalid();}
        public void requireForScope(NoticeDeliveryScheduler.TenantInvocation expected,NoticeInternalWriteScope scope) {
            requireInvocation(expected);if(scope==null || scope.isPlatformIdentity() || scope.getPublishSource()!=NoticePublishSource.DELIVERY_RECOVERY
                || !tenantCode.equals(scope.getTenantCode()) || !Long.valueOf(tenantId).equals(scope.getTenantId()))throw invalid();
        }
        public void requireCandidateScope(NoticeInternalWriteScope scope) {
            requireCurrent();requireForScope(invocation,scope);
        }
        public static Claim requirePeriodSource(Claim claim,NoticeInternalWriteScope scope) {
            if(claim==null)throw invalid();claim.requireCandidateScope(scope);
            if (!("CLOSING_COMPLETED".equals(claim.task.noticeType()) || "CLOSING_FAILED".equals(claim.task.noticeType())
                || claim.isAgedAssetReminder())) throw invalid();
            return claim;
        }
        public boolean isAgedAssetReminder() { requireCurrent(); return "AGED_ASSET_REMINDER".equals(task.noticeType()); }
        public static Claim requireVoucherSource(Claim claim,NoticeInternalWriteScope scope) {
            if(claim==null)throw invalid();claim.requireCandidateScope(scope);
            if (!("VOUCHER_REVIEW_RETURNED".equals(claim.task.noticeType()) || "VOUCHER_POSTED".equals(claim.task.noticeType()))
                || candidateProblem(claim.task, claim.tenantCode) != null) throw invalid();
            return claim;
        }
        public static Claim requirePendingVoucherSource(Claim claim, NoticeInternalWriteScope scope) {
            if (claim == null) throw invalid();
            claim.requireCandidateScope(scope);
            if (!"VOUCHER_PENDING_REVIEW".equals(claim.task.noticeType())) throw invalid();
            return claim;
        }
        public static Claim requireCrossAuthorizationSource(Claim claim, NoticeInternalWriteScope scope) {
            if (claim == null) throw invalid();
            claim.requireCandidateScope(scope);
            if (crossAuthorizationType(claim.task.noticeType()) == null) throw invalid();
            return claim;
        }
        public static Claim requireInitializationSource(Claim claim, NoticeInternalWriteScope scope) {
            if (claim == null) throw invalid();
            claim.requireCandidateScope(scope);
            if (!NoticeClosure.TENANT_INITIALIZATION_COMPLETED.name().equals(claim.task.noticeType())
                    || !Long.toString(claim.tenantId).equals(claim.task.sourceObjectRef())) throw invalid();
            return claim;
        }
        public InitializationNoticeSource getInitializationSource() {
            requireCurrent();
            return new InitializationNoticeSource(task.initiatorId(), task.sourceProofRef(), task.resultRevision());
        }
        public static Claim requireClosingReminderSource(Claim claim, NoticeInternalWriteScope scope) {
            if (claim == null) throw invalid();
            claim.requireCandidateScope(scope);
            if (!"CLOSING_REMINDER".equals(claim.task.noticeType())) throw invalid();
            return claim;
        }
        private java.time.YearMonth closingReminderPeriod() {
            requireCurrent();
            if (!"CLOSING_REMINDER".equals(task.noticeType())) throw invalid();
            return NoticeClosure.reminderPeriod(Long.parseLong(task.sourceObjectRef()));
        }
        public int getClosingReminderYear() {return closingReminderPeriod().getYear();}
        public int getClosingReminderMonth() {return closingReminderPeriod().getMonthValue();}
        public static Claim requireDepreciationReminderSource(Claim claim, NoticeInternalWriteScope scope) {
            if (claim == null) throw invalid();
            claim.requireCandidateScope(scope);
            if (!"DEPRECIATION_PENDING".equals(claim.task.noticeType())) throw invalid();
            return claim;
        }
        public java.time.YearMonth depreciationReminderPeriod() {
            requireCurrent();
            if (!"DEPRECIATION_PENDING".equals(task.noticeType())) throw invalid();
            return NoticeClosure.reminderPeriod(Long.parseLong(task.sourceObjectRef()));
        }
        public long getCrossAuthorizationId() {
            requireCurrent();
            if (crossAuthorizationType(task.noticeType()) == null) throw invalid();
            return Long.parseLong(task.sourceObjectRef());
        }
        public long getVoucherId() {
            requireCurrent();
            if (!"VOUCHER_REVIEW_RETURNED".equals(task.noticeType()) && !"VOUCHER_PENDING_REVIEW".equals(task.noticeType())
                && !"VOUCHER_POSTED".equals(task.noticeType())) throw invalid();
            return Long.parseLong(task.sourceObjectRef());
        }
        public NoticeDeliveryMapper.PendingTask getTask(){requireCurrent();return task;}
        public long getAttemptId(){requireCurrent();return attemptId;}public int getAttemptNo(){requireCurrent();return task.attemptNo()+1;}
        public long getFence(){requireCurrent();return task.fence()+1;}public long getClaimedRevision(){requireCurrent();return task.revision()+1;}
        public byte[] getWorker(){requireCurrent();return worker.clone();}public long getRecipientUserId(){return recipientUserId();}
        public long recipientUserId(){requireCurrent();return task.recipientUserId();}
        public long employeeId(){requireCurrent();return ByteBuffer.wrap(task.targetBindingRef()).getLong();}
        public byte[] applicationRef(){requireCurrent();return task.applicationRef();}
        public long applicationRevision(){requireCurrent();return task.applicationRevision();}
        public byte[] sourceIdentityEpoch(){requireCurrent();return task.sourceIdentityEpoch();}
        public byte[] bindingRevision(){requireCurrent();return task.bindingRevision();}
        public byte[] claimQualificationRevision(){requireCurrent();return claimRevision.clone();}
        public byte[] getClaimQualificationRevision(){return claimQualificationRevision();}
        @Override public void close(){active=false;}
        @Override public String toString(){return "Claim[通知真实领取]";}
    }
    private record ClaimData(long tenantId,String tenantCode,NoticeDeliveryMapper.PendingTask task,long attemptId,byte[] worker,byte[] claimRevision) {
        private ClaimData {worker=worker.clone();claimRevision=claimRevision.clone();}
        Claim bind(NoticeDeliveryScheduler.TenantInvocation invocation){
            if(invocation.tenantId()!=tenantId || !tenantCode.equals(invocation.tenantCode()))throw invalid();
            return new Claim(invocation,task,attemptId,worker,claimRevision);
        }
    }
    private record Permit(ClaimData data,byte[] permit,Outbound outbound,long startedNanos) {private Permit{permit=permit.clone();}}
    static final class ResultObservation {
        private final ClaimData data;private final Thread owner=Thread.currentThread();
        private ResultObservation(ClaimData data){this.data=data;}
        void require(){if(owner!=Thread.currentThread())throw invalid();}
        long tenantId(){require();return data.tenantId();}String tenantCode(){require();return data.tenantCode();}
    }
}
