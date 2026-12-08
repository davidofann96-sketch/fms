package com.fms.auth;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.core.Ordered;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.ConnectionProxy;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 证明仍在原主事务的调用方业务回调内，不授予身份、权限或表路由。 */
@Component
public final class PrimaryTransactionContexts {
    private final PlatformTransactionManager manager;
    private final DataSource dataSource;

    public PrimaryTransactionContexts(PlatformTransactionManager manager, DataSource source) {
        if (!(manager instanceof DataSourceTransactionManager jdbc)) {
            throw new IllegalArgumentException("可信上下文需要原主JDBC事务管理器");
        }
        this.manager = manager;
        this.dataSource = Objects.requireNonNull(jdbc.getDataSource());
        if (!usesDataSource(source)) throw new IllegalArgumentException("主事务数据源不一致");
    }

    /** 证明窗口仅限业务回调；最终重核须在返回前完成，SQL锁仍持有至原事务结束。 */
    public <T> T execute(TransactionTemplate ownerTemplate, TransactionCallback<T> callback) {
        Objects.requireNonNull(callback);
        if (ownerTemplate == null || ownerTemplate.getClass() != TransactionTemplate.class
            || ownerTemplate.getTransactionManager() != manager) {
            throw new IllegalStateException("主事务模板或管理器不一致");
        }
        TransactionTemplate execution = new TransactionTemplate(manager, ownerTemplate);
        if (execution.getPropagationBehavior() != TransactionDefinition.PROPAGATION_REQUIRED
            || execution.getIsolationLevel() != TransactionDefinition.ISOLATION_READ_COMMITTED
            || TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.hasResource(dataSource)) {
            throw new IllegalStateException("可信上下文必须从独立READ_COMMITTED主事务入口建立");
        }
        return execution.execute(status -> {
            if (!status.isNewTransaction() || status.isCompleted()) {
                throw new IllegalStateException("缺少新建原主事务");
            }
            Object resource = TransactionSynchronizationManager.getResource(dataSource);
            if (!(resource instanceof ConnectionHolder holder)) {
                throw new IllegalStateException("缺少原主事务连接");
            }
            Boundary boundary = new Boundary(status, holder);
            TransactionSynchronizationManager.registerSynchronization(boundary);
            try {
                boundary.assertCurrent(boundary.generation);
                T result = callback.doInTransaction(status);
                synchronized (boundary) {
                    if (boundary.rejected) throw new IllegalStateException("原主事务绑定已损坏，不能返回成功结果");
                    boundary.assertCurrent(boundary.generation);
                    if (status.isRollbackOnly()) throw new IllegalStateException("原主事务已标为回滚，不能返回成功结果");
                    boundary.open = false;
                }
                return result;
            } finally {
                // Spring提交回调已越过本地回滚入口检查，不能再承接业务证明。
                synchronized (boundary) { boundary.open = false; }
            }
        });
    }

    public CurrentTransaction requireCurrent() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
                if (synchronization instanceof Boundary boundary && boundary.owner == this) {
                    CurrentTransaction current = new CurrentTransaction(boundary);
                    current.assertBound(boundary.connection);
                    return current;
                }
            }
        }
        throw new IllegalStateException("缺少原主事务业务阶段证明");
    }

    public boolean usesDataSource(DataSource source) {
        return source == dataSource || source instanceof TransactionAwareDataSourceProxy proxy
            && proxy.getTargetDataSource() == dataSource;
    }

    DataSource dataSource() { return dataSource; }

    public final class CurrentTransaction implements AutoCloseable {
        private final Boundary boundary;
        private final Object generation;
        private volatile boolean active = true;

        private CurrentTransaction(Boundary boundary) {
            this.boundary = boundary;
            this.generation = boundary.generation;
        }

        public void assertBound(Connection expected) {
            try {
                if (!active) throw new IllegalStateException("原主事务证明已失效");
                boundary.assertCurrent(generation);
                if (physical(expected) != boundary.physicalConnection) {
                    throw new IllegalStateException("原主事务连接不一致");
                }
            } catch (SQLException failure) {
                active = false;
                throw new IllegalStateException("无法核实原主事务连接");
            } catch (RuntimeException | Error failure) {
                active = false;
                throw failure;
            }
        }

        void rejectBinding() {
            active = false;
            synchronized (boundary) {
                if (boundary.suspended || generation != boundary.generation || boundary.status.isCompleted()) {
                    throw new IllegalStateException("该证明不能拒绝当前事务阶段");
                }
                if (boundary.rejected) return;
                if (!boundary.open) throw new IllegalStateException("原主事务业务阶段已关闭");
                // 异线程只锁存原事务失败；与业务出口同锁，避免最后一次检查后才记录。
                boundary.rejected = true;
                if (boundary.thread == Thread.currentThread()) {
                    boundary.open = false;
                    boundary.status.setRollbackOnly();
                }
            }
        }

        void assertCurrent() { assertBound(boundary.connection); }

        @Override public void close() { active = false; }
    }

    private final class Boundary implements TransactionSynchronization {
        private final PrimaryTransactionContexts owner = PrimaryTransactionContexts.this;
        private final TransactionStatus status;
        private final ConnectionHolder holder;
        private final Connection connection;
        private final Connection physicalConnection;
        private final Thread thread = Thread.currentThread();
        private volatile Object generation = new Object();
        private volatile boolean open = true;
        private volatile boolean suspended;
        private volatile boolean rejected;

        private Boundary(TransactionStatus status, ConnectionHolder holder) {
            this.status = status;
            this.holder = holder;
            this.connection = holder.getConnection();
            try {
                this.physicalConnection = physical(connection);
            } catch (SQLException failure) {
                throw new IllegalStateException("无法核实原主事务连接");
            }
        }

        private void assertCurrent(Object expectedGeneration) {
            if (!open || generation != expectedGeneration) {
                throw new IllegalStateException("原主事务业务阶段已失效");
            }
            assertOriginalBinding();
        }

        private void assertOriginalBinding() {
            if (rejected || suspended || thread != Thread.currentThread() || status.isCompleted()
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || !Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),
                    Connection.TRANSACTION_READ_COMMITTED)
                || TransactionSynchronizationManager.getResource(dataSource) != holder
                || holder.getConnection() != connection
                || !TransactionSynchronizationManager.getSynchronizations().contains(this)) {
                throw new IllegalStateException("原主事务业务阶段已失效");
            }
            try {
                if (physical(connection) != physicalConnection || connection.isClosed() || connection.getAutoCommit()
                    || connection.getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED) {
                    throw new IllegalStateException("原主事务连接状态已失效");
                }
            } catch (SQLException failure) {
                throw new IllegalStateException("无法核实原主事务连接");
            }
        }

        @Override public int getOrder() { return Ordered.HIGHEST_PRECEDENCE; }
        @Override public synchronized void suspend() { suspended = true; generation = new Object(); }
        @Override public synchronized void resume() { generation = new Object(); suspended = false; }
        @Override public void beforeCommit(boolean readOnly) {
            if (open || status.isRollbackOnly()) throw new IllegalStateException("原主事务业务阶段不能提交");
            assertOriginalBinding();
        }
        @Override public void beforeCompletion() { open = false; }
        @Override public void afterCompletion(int completionStatus) { open = false; }
    }

    private static Connection physical(Connection connection) throws SQLException {
        var seen = Collections.newSetFromMap(new IdentityHashMap<Connection, Boolean>());
        Connection current = Objects.requireNonNull(connection);
        while (current instanceof ConnectionProxy proxy) {
            if (!seen.add(current)) throw new IllegalStateException("主连接包装存在循环");
            current = Objects.requireNonNull(proxy.getTargetConnection());
        }
        return current;
    }
}
