package com.fms.notice;

import com.fms.tenant.TenantCodeValidator;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 定期恢复租约并在真实渠道适配可用时处理持久通知任务。 */
@Component
public final class NoticeDeliveryScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(NoticeDeliveryScheduler.class);
    private final NoticeDeliveryRecoveryService recovery;
    private final NoticeDeliveryService delivery;
    private final java.util.concurrent.atomic.AtomicLong lastObservation=new java.util.concurrent.atomic.AtomicLong();

    public NoticeDeliveryScheduler(NoticeDeliveryRecoveryService recovery,NoticeDeliveryService delivery) {
        this.recovery = recovery;this.delivery=delivery;
    }

    @Scheduled(fixedDelay = 30000)
    public void recoverExpiredLeases() {
        Invocation invocation = new Invocation();
        try {
            long now=System.nanoTime(),previous=lastObservation.get();
            boolean observe=(previous==0 || now-previous>=java.util.concurrent.TimeUnit.MINUTES.toNanos(5))
                && lastObservation.compareAndSet(previous,now==0?1:now);
            NoticeDeliveryMapper.DeliveryMetrics totals=emptyMetrics();
            boolean observationComplete=true;
            long cursor = 0;
            int failed = 0;
            while (true) {
                List<NoticeDeliveryMapper.TenantCandidate> candidates = recovery.nextTenants(invocation, cursor);
                if (candidates.isEmpty()) break;
                for (var candidate : candidates) {
                    if (candidate == null || candidate.tenantId() == null || candidate.tenantId() <= cursor
                        || candidate.tenantCode() == null || candidate.status() == null
                        || !("enabled".equals(candidate.status()) || "disabled".equals(candidate.status()))) {
                        throw new IllegalStateException("通知恢复目录事实不可核");
                    }
                    TenantCodeValidator.requireValid(candidate.tenantCode());
                    cursor = candidate.tenantId();
                    if (!"enabled".equals(candidate.status())) continue;
                    try {
                        var target=new TenantInvocation(invocation,cursor,candidate.tenantCode());
                        recovery.recover(target);delivery.dispatch(target);
                        if(observe)totals=combine(totals,recovery.observe(target));
                    } catch (RuntimeException failure) {
                        failed++;
                        if(observe)observationComplete=false;
                    }
                }
                if (candidates.size() < 100) break;
            }
            long identityCursor=0;
            while(true) {
                List<Long> identities=recovery.nextPlatformIdentities(invocation,identityCursor);
                if(identities.isEmpty())break;
                for(Long identity:identities) {
                    if(identity==null || identity<=identityCursor)throw new IllegalStateException("平台通知恢复身份不可核");
                    identityCursor=identity;
                    try {recovery.recoverPlatform(new PlatformInvocation(invocation,identity));}
                    catch(RuntimeException failure){failed++;}
                }
                if(identities.size()<100)break;
            }
            if(observe) {
                try {totals=combine(totals,recovery.observePlatform(invocation));}
                catch(RuntimeException failure){failed++;observationComplete=false;}
                if(observationComplete)LOG.info("通知投递状态（启用企业及平台）：待处理={} 最早={}，未知={} 最早={}，资格阻断={} 最早={}，无接收人来源={} 最早={}",
                    totals.backlogCount(),totals.backlogSince(),totals.unknownCount(),totals.unknownSince(),
                    totals.blockedCount(),totals.blockedSince(),totals.noRecipientCount(),totals.noRecipientSince());
            }
            if (failed > 0) LOG.warn("通知投递租约恢复失败的范围数：{}", failed);
        } finally {
            invocation.finish();
        }
    }

    private static NoticeDeliveryMapper.DeliveryMetrics emptyMetrics() {
        return new NoticeDeliveryMapper.DeliveryMetrics(0L,null,0L,null,0L,null,0L,null);
    }
    private static NoticeDeliveryMapper.DeliveryMetrics combine(NoticeDeliveryMapper.DeliveryMetrics a,NoticeDeliveryMapper.DeliveryMetrics b) {
        if(a==null || b==null)throw new IllegalStateException("通知投递统计不可核");
        valid(a.backlogCount(),a.backlogSince());valid(b.backlogCount(),b.backlogSince());
        valid(a.unknownCount(),a.unknownSince());valid(b.unknownCount(),b.unknownSince());
        valid(a.blockedCount(),a.blockedSince());valid(b.blockedCount(),b.blockedSince());
        valid(a.noRecipientCount(),a.noRecipientSince());valid(b.noRecipientCount(),b.noRecipientSince());
        return new NoticeDeliveryMapper.DeliveryMetrics(Math.addExact(a.backlogCount(),b.backlogCount()),earliest(a.backlogSince(),b.backlogSince()),
            Math.addExact(a.unknownCount(),b.unknownCount()),earliest(a.unknownSince(),b.unknownSince()),
            Math.addExact(a.blockedCount(),b.blockedCount()),earliest(a.blockedSince(),b.blockedSince()),
            Math.addExact(a.noRecipientCount(),b.noRecipientCount()),earliest(a.noRecipientSince(),b.noRecipientSince()));
    }
    private static void valid(Long count,java.time.LocalDateTime since) {
        if(count==null || count<0 || (count==0)!=(since==null))throw new IllegalStateException("通知投递统计不可核");
    }
    private static java.time.LocalDateTime earliest(java.time.LocalDateTime a,java.time.LocalDateTime b) {
        return a==null?b:b==null?a:a.isBefore(b)?a:b;
    }

    public static final class Invocation {
        private final Thread owner = Thread.currentThread();
        private boolean active = true;
        private Invocation() { }
        public void requireCurrentInvocation() {
            if (!active || owner != Thread.currentThread()) throw new IllegalStateException("通知恢复任务已失效");
        }
        private void finish() { requireCurrentInvocation(); active = false; }
    }

    public static final class PlatformInvocation {
        private final Invocation invocation;private final long identityId;
        private PlatformInvocation(Invocation invocation,long identityId){this.invocation=invocation;this.identityId=identityId;}
        public void requireCurrentInvocation(){invocation.requireCurrentInvocation();if(identityId<=0)throw new IllegalStateException("平台通知身份无效");}
        public long identityId(){requireCurrentInvocation();return identityId;}
    }

    static TenantInvocation resultInvocation(NoticeDeliveryService.ResultObservation observation) {
        if (observation == null) throw new IllegalStateException("通知结果来源缺失");
        observation.require();
        return new TenantInvocation(new Invocation(), observation.tenantId(), observation.tenantCode(), true);
    }

    /** 固定轮询绑定原目录目标，结果记录绑定原发送许可的企业。 */
    public static final class TenantInvocation {
        private final Invocation invocation;
        private final long tenantId;
        private final String tenantCode;
        private final boolean resultObservation;
        private TenantInvocation(Invocation invocation,long tenantId,String tenantCode) {this(invocation,tenantId,tenantCode,false);}
        private TenantInvocation(Invocation invocation,long tenantId,String tenantCode,boolean resultObservation) {
            this.invocation=invocation;this.tenantId=tenantId;this.tenantCode=tenantCode;this.resultObservation=resultObservation;
        }
        void finishResult() {
            if (!isResultObservation()) throw new IllegalStateException("通知结果范围无效");
            invocation.finish();
        }
        public boolean isResultObservation() { requireCurrentInvocation(); return resultObservation; }
        public void requireCurrentInvocation() { invocation.requireCurrentInvocation(); }
        public long tenantId() { requireCurrentInvocation(); return tenantId; }
        public String tenantCode() { requireCurrentInvocation(); return tenantCode; }
    }
}
