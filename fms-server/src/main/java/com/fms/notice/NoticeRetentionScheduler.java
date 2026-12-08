package com.fms.notice;

import com.fms.audit.AuditService;
import java.sql.Connection;
import java.time.LocalDateTime;
import java.time.ZoneId;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 已读通知保留 90 天；定时任务固定按上海时区执行。 */
@Component
public class NoticeRetentionScheduler {
    private static final Logger LOG = LoggerFactory.getLogger(NoticeRetentionScheduler.class);
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private final NoticeService noticeService;
    private final AuditService fixtureAudit;
    private final boolean legacyFixture;

    @Autowired
    NoticeRetentionScheduler(NoticeService noticeService) {
        this(noticeService, null, false);
    }

    NoticeRetentionScheduler(NoticeService noticeService, AuditService fixtureAudit) {
        this(noticeService, fixtureAudit, false);
    }

    private NoticeRetentionScheduler(NoticeService noticeService, AuditService fixtureAudit, boolean legacyFixture) {
        this.noticeService = noticeService;
        this.fixtureAudit = fixtureAudit;
        this.legacyFixture = legacyFixture;
    }

    static NoticeRetentionScheduler legacyFixture(NoticeService noticeService, AuditService auditService) {
        return new NoticeRetentionScheduler(noticeService, auditService, true);
    }

    @Scheduled(cron = "0 5 0 * * *", zone = "Asia/Shanghai")
    public void purgeDaily() {
        purge(new TaskInvocation(LocalDateTime.now(SHANGHAI), false));
    }

    void purge(LocalDateTime now) {
        if (!legacyFixture) throw new IllegalStateException("裸通知保留截止时间仅供显式隔离夹具使用");
        purge(new TaskInvocation(now, true));
    }

    private void purge(TaskInvocation invocation) {
        invocation.begin();
        try {
            int purged = noticeService.purgeReadBefore(invocation);
            if (invocation.isLegacyFixture()) {
                fixtureAudit.record("system", "清理过期已读通知", "通知管理", "notice-retention",
                    "截止时间=" + invocation.cutoff(), "清理数量=" + purged);
            } else {
                LOG.info("已读通知保留清理完成，截止时间={}，清理数量={}", invocation.cutoff(), purged);
            }
        } finally {
            invocation.finish();
        }
    }

    /** 固定保留任务的短期证明；只能由本调度器构造并绑定同一RC主事务。 */
    public static final class TaskInvocation {
        private final LocalDateTime runAt;
        private final LocalDateTime cutoff;
        private final boolean legacyFixture;
        private final Thread owner = Thread.currentThread();
        private boolean active;
        private boolean finished;
        private DataSource source;
        private ConnectionHolder holder;
        private Connection connection;

        private TaskInvocation(LocalDateTime runAt, boolean legacyFixture) {
            this.runAt = java.util.Objects.requireNonNull(runAt, "通知保留任务时点不能为空");
            this.cutoff = runAt.minusDays(90);
            this.legacyFixture = legacyFixture;
        }

        void begin() {
            if (Thread.currentThread() != owner || active || finished) throw invalid();
            active = true;
        }

        LocalDateTime cutoff() {
            requireCurrentInvocation();
            return cutoff;
        }

        boolean isLegacyFixture() {
            requireCurrentInvocation();
            return legacyFixture;
        }

        static TaskInvocation forTest(LocalDateTime runAt) {
            return new TaskInvocation(runAt, true);
        }

        public void requireCurrentInvocation() {
            if (Thread.currentThread() != owner || !active || finished) throw invalid();
        }

        public void bindTransaction(DataSource currentSource, ConnectionHolder currentHolder,
            Connection currentConnection) {
            requireCurrentInvocation();
            if (currentSource == null || currentHolder == null || currentConnection == null
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.getResource(currentSource) != currentHolder
                || currentHolder.getConnection() != currentConnection) throw invalid();
            if (source == null) {
                source = currentSource;
                holder = currentHolder;
                connection = currentConnection;
            } else if (source != currentSource || holder != currentHolder || connection != currentConnection) {
                throw invalid();
            }
        }

        public void requireCurrentTransaction(DataSource currentSource, ConnectionHolder currentHolder,
            Connection currentConnection) {
            requireCurrentInvocation();
            if (source == null || source != currentSource || holder != currentHolder || connection != currentConnection
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.getResource(currentSource) != currentHolder
                || currentHolder.getConnection() != currentConnection) throw invalid();
        }

        void finish() {
            if (Thread.currentThread() != owner || !active || finished) throw invalid();
            active = false;
            finished = true;
        }

        private static IllegalStateException invalid() {
            return new IllegalStateException("通知保留任务来源或事务绑定已失效");
        }

        @Override public String toString() { return "NoticeRetentionInvocation[固定90日保留任务]"; }
    }
}
