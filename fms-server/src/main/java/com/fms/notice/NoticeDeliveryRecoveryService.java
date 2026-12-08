package com.fms.notice;

import com.fms.auth.PrimaryTransactionContexts;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantTableRouteService;
import java.sql.Connection;
import java.util.HashSet;
import java.util.List;
import javax.sql.DataSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 各次目录分页和单企业租约恢复分别提交；未知结果不进入重发队列。 */
@Service
public class NoticeDeliveryRecoveryService {
    private final DataSource source;
    private final SqlSessionTemplate sessions;
    private final TenantLifecycleWriteGuard lifecycle;
    private final TenantTableRouteService routes;
    private final PrimaryTransactionContexts transactionContexts;
    private final TransactionTemplate directoryTransaction;
    private final TransactionTemplate recoveryTransaction;

    public NoticeDeliveryRecoveryService(DataSource source, SqlSessionTemplate sessions,
        TenantLifecycleWriteGuard lifecycle, TenantTableRouteService routes,
        PrimaryTransactionContexts transactionContexts, PlatformTransactionManager transactionManager) {
        this.source = source;
        this.sessions = sessions;
        this.lifecycle = lifecycle;
        this.routes = routes;
        this.transactionContexts = transactionContexts;
        this.directoryTransaction = new TransactionTemplate(transactionManager);
        this.directoryTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.directoryTransaction.setReadOnly(true);
        this.recoveryTransaction = new TransactionTemplate(transactionManager);
        this.recoveryTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public List<NoticeDeliveryMapper.TenantCandidate> nextTenants(NoticeDeliveryScheduler.Invocation invocation,
        long afterId) {
        if (invocation == null || afterId < 0) throw invalid();
        invocation.requireCurrentInvocation();
        return transactionContexts.execute(directoryTransaction, status -> loadNextTenants(invocation, afterId));
    }

    private List<NoticeDeliveryMapper.TenantCandidate> loadNextTenants(NoticeDeliveryScheduler.Invocation invocation,
        long afterId) {
        DirectoryScope scope = new DirectoryScope(source, sessions, invocation, afterId);
        try {
            List<NoticeDeliveryMapper.TenantCandidate> rows = scope.execute(
                () -> sessions.getMapper(NoticeDeliveryMapper.class).nextTenantsSql(scope));
            if (rows == null || rows.size() > 100) throw invalid();
            return List.copyOf(rows);
        } finally {
            scope.close();
        }
    }

    public List<Long> nextPlatformIdentities(NoticeDeliveryScheduler.Invocation invocation,long afterId) {
        if(invocation==null || afterId<0)throw invalid();invocation.requireCurrentInvocation();
        return transactionContexts.execute(directoryTransaction,status -> {
            DirectoryScope scope=new DirectoryScope(source,sessions,invocation,afterId);
            try {
                var rows=scope.execute(() -> sessions.getMapper(NoticeDeliveryMapper.class).nextPlatformIdentitiesSql(scope));
                if(rows==null || rows.size()>100)throw invalid();return List.copyOf(rows);
            } finally {scope.close();}
        });
    }

    public void recoverPlatform(NoticeDeliveryScheduler.PlatformInvocation invocation) {
        if(invocation==null)throw invalid();invocation.requireCurrentInvocation();
        transactionContexts.execute(recoveryTransaction,status -> {
            requireSession(source,sessions,false);
            var rows=sessions.getMapper(NoticeRecipientMapper.class).lockPasswordExpirationIdentity(invocation.identityId());
            if(rows==null || rows.size()!=1 || !Long.valueOf(invocation.identityId()).equals(rows.getFirst()))throw invalid();
            try(var proof=new PlatformRecoveryProof(source,sessions,invocation);
                var scope=routes.currentPlatformNoticeDeliveryRecoveryWrite(proof)) {recoverScope(scope);}
            return null;
        });
    }

    public void recover(NoticeDeliveryScheduler.TenantInvocation invocation) {
        if (invocation == null) throw invalid();
        invocation.requireCurrentInvocation();
        transactionContexts.execute(recoveryTransaction, status -> {
            recoverInTransaction(invocation);
            return null;
        });
    }

    /** 固定worker范围内仅投影任务状态计数与最早时间，不返回目标或内容。 */
    NoticeDeliveryMapper.DeliveryMetrics observe(NoticeDeliveryScheduler.TenantInvocation invocation) {
        if(invocation==null)throw invalid();invocation.requireCurrentInvocation();
        return transactionContexts.execute(recoveryTransaction,status -> {
            lifecycle.lockForExclusiveEnabledTenant(invocation.tenantCode());requireSession(source,sessions,false);
            try(var scope=routes.currentNoticeDeliveryRecoveryWrite(invocation)) {
                return sessions.getMapper(NoticeDeliveryMapper.class).metrics(scope);
            }
        });
    }

    NoticeDeliveryMapper.DeliveryMetrics observePlatform(NoticeDeliveryScheduler.Invocation invocation) {
        if(invocation==null)throw invalid();invocation.requireCurrentInvocation();
        return transactionContexts.execute(directoryTransaction,status -> {
            try(var scope=new DirectoryScope(source,sessions,invocation,0)) {
                return scope.execute(() -> sessions.getMapper(NoticeDeliveryMapper.class).platformMetricsSql(scope));
            }
        });
    }

    private void recoverInTransaction(NoticeDeliveryScheduler.TenantInvocation invocation) {
        lifecycle.lockForExclusiveEnabledTenant(invocation.tenantCode());
        requireSession(source, sessions, false);
        try (var scope = routes.currentNoticeDeliveryRecoveryWrite(invocation)) {recoverScope(scope);}
    }

    private void recoverScope(TenantTableRouteService.NoticeInternalWriteScope scope) {
            NoticeDeliveryMapper mapper = sessions.getMapper(NoticeDeliveryMapper.class);
            List<NoticeDeliveryMapper.ExpiredLease> tasks = mapper.expiredLeases(scope);
            if (tasks == null || tasks.size() > 100) throw invalid();
            var seen = new HashSet<Long>();
            for (var task : tasks) {
                if (task == null || task.taskId() == null || task.taskId() <= 0 || !seen.add(task.taskId())
                    || task.fence() == null || task.fence() <= 0 || task.revision() == null || task.revision() <= 0
                    || !("CLAIMED".equals(task.state()) || "IN_FLIGHT".equals(task.state()))) throw invalid();
                if ("CLAIMED".equals(task.state()) && task.currentAttemptId() != null
                    && task.currentAttemptId() > 0) {
                    int changed = mapper.recoverUnpermittedClaim(scope, task);
                    if (changed == 1) {
                        if (mapper.recordRecovery(scope, task, "NOT_SENT_LEASE_EXPIRED") != 1) throw invalid();
                        continue;
                    }
                    if (changed != 0) throw invalid();
                }
                String reason = "IN_FLIGHT".equals(task.state()) ? "LEASE_EXPIRED" : "CLAIM_PROOF_UNAVAILABLE";
                if (mapper.markUnknown(scope, task, reason) != 1) throw invalid();
                if (task.currentAttemptId() != null && task.currentAttemptId() > 0) {
                    int recorded = mapper.recordRecovery(scope, task, "UNKNOWN");
                    if (recorded < 0 || recorded > 1) throw invalid();
                }
            }
    }

    static ConnectionHolder requireSession(DataSource source, SqlSessionTemplate sessions, boolean readOnly) {
        if (source == null || sessions == null || !TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly() != readOnly
            || !Integer.valueOf(Connection.TRANSACTION_READ_COMMITTED)
                .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
            || !(TransactionSynchronizationManager.getResource(source) instanceof ConnectionHolder holder)) throw invalid();
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (environment == null || environment.getDataSource() != source
            || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)
            || sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE
            || sessions.getConnection() != holder.getConnection()) throw invalid();
        try {
            if (holder.getConnection().getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED
                || (!readOnly && holder.getConnection().isReadOnly())) throw invalid();
        } catch (java.sql.SQLException unavailable) {
            throw invalid();
        }
        return holder;
    }

    /** 只由恢复入口在原身份行锁成功后创建；不授本人或任意其他身份访问能力。 */
    public static final class PlatformRecoveryProof implements AutoCloseable {
        private final DataSource source;private final SqlSessionTemplate sessions;
        private final NoticeDeliveryScheduler.PlatformInvocation invocation;private final ConnectionHolder holder;
        private final Connection connection;private final Thread owner=Thread.currentThread();private boolean active=true;
        private PlatformRecoveryProof(DataSource source,SqlSessionTemplate sessions,NoticeDeliveryScheduler.PlatformInvocation invocation) {
            this.source=source;this.sessions=sessions;this.invocation=invocation;this.holder=requireSession(source,sessions,false);
            this.connection=holder.getConnection();requireCurrentTransaction(source,holder,connection);
        }
        public void requireCurrentTransaction(DataSource expected,ConnectionHolder expectedHolder,Connection expectedConnection) {
            invocation.requireCurrentInvocation();
            if(!active || owner!=Thread.currentThread() || expected!=source || expectedHolder!=holder || expectedConnection!=connection
                || requireSession(source,sessions,false)!=holder || holder.getConnection()!=connection)throw invalid();
        }
        public long identityId(){requireCurrentTransaction(source,holder,connection);return invocation.identityId();}
        @Override public void close(){active=false;}
        @Override public String toString(){return "平台通知恢复身份范围";}
    }

    public static final class DirectoryScope implements AutoCloseable {
        private final DataSource source;
        private final SqlSessionTemplate sessions;
        private final NoticeDeliveryScheduler.Invocation invocation;
        private final ConnectionHolder holder;
        private final Connection connection;
        private final Thread owner = Thread.currentThread();
        private final long afterId;
        private boolean active = true;
        private boolean beforeSql;
        private boolean claimed;

        private DirectoryScope(DataSource source, SqlSessionTemplate sessions,
            NoticeDeliveryScheduler.Invocation invocation, long afterId) {
            this.source = source;
            this.sessions = sessions;
            this.invocation = invocation;
            this.afterId = afterId;
            this.holder = requireSession(source, sessions, true);
            this.connection = holder.getConnection();
            requireBound();
        }

        private <T> T execute(java.util.function.Supplier<T> sql) {
            requireBound();
            if (beforeSql || claimed) throw invalid();
            beforeSql = true;
            Throwable failure = null;
            try {
                return sql.get();
            } catch (RuntimeException | Error thrown) {
                failure = thrown;
                throw thrown;
            } finally {
                try {
                    if (!claimed) throw invalid();
                    requireBound();
                } catch (RuntimeException | Error cleanup) {
                    if (failure == null) throw cleanup;
                    if (failure != cleanup) failure.addSuppressed(cleanup);
                } finally {
                    beforeSql = false;
                    claimed = false;
                }
            }
        }

        public static DirectoryScope requireForSql(DirectoryScope scope) {
            if (scope == null) throw invalid();
            scope.requireBound();
            if (!scope.beforeSql || scope.claimed) throw invalid();
            scope.claimed = true;
            return scope;
        }

        public long getAfterId() {
            requireBound();
            if (!beforeSql || !claimed) throw invalid();
            return afterId;
        }

        private void requireBound() {
            invocation.requireCurrentInvocation();
            if (!active || owner != Thread.currentThread() || requireSession(source, sessions, true) != holder
                || holder.getConnection() != connection) throw invalid();
        }

        @Override public void close() { active = false; }
    }

    private static TenantLifecycleFenceException invalid() {
        return new TenantLifecycleFenceException("通知投递恢复来源或事务不可核");
    }
}
