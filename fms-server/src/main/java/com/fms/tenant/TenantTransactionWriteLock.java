package com.fms.tenant;

import java.util.concurrent.locks.ReentrantLock;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 当前进程内按租户串行化业务写入的事务锁。
 *
 * <p>该组件只负责 JVM 锁和事务生命周期，不读取业务仓储。调用方必须先取得
 * 生命周期数据库锁，再调用本组件；锁会一直持有到当前事务的
 * {@code afterCompletion}。</p>
 */
@Component
public class TenantTransactionWriteLock {
    private static final int STRIPE_COUNT = 256;
    private final ReentrantLock[] locks = new ReentrantLock[STRIPE_COUNT];

    public TenantTransactionWriteLock() {
        for (int i = 0; i < locks.length; i++) {
            locks[i] = new ReentrantLock();
        }
    }

    /**
     * 在当前实际 Spring 事务中取得租户 JVM 写锁；同一事务重复取得同一编码幂等。
     */
    public void lock(String tenantCode) {
        lock(tenantCode, false);
    }

    /** 首次排他SQL之前核验事务和本线程锁，不提前取得JVM锁。 */
    public void requireExclusiveLifecycleAvailable(String tenantCode) {
        TenantCodeValidator.requireValid(tenantCode);
        requireActualTransaction();
        if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()
            || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())) {
            throw new TenantLifecycleFenceException("首次排他锁必须使用可写 READ_COMMITTED 事务");
        }
        LockReleaseSynchronization existing = currentSynchronization(tenantCode);
        if (existing != null && !existing.exclusiveLifecycle) {
            throw new TenantLifecycleFenceException("同一事务不能从共享生命周期锁升级为排他锁");
        }
        requireCurrentTransactionOwnsHeldStripe(lockFor(tenantCode));
    }

    /** 数据库排他锁及目录核验完成后登记同一企业的排他模式。 */
    public void lockExclusiveLifecycle(String tenantCode) {
        requireExclusiveLifecycleAvailable(tenantCode);
        lock(tenantCode, true);
    }

    /** 13已锁双方排他生命周期SQL后，按真实条带顺序取所需JVM锁。 */
    public void lockCrossAuthorizationPair(com.fms.crossauth.CrossTenantLifecycleLockCoordinator.LockedPairProof proof) {
        if (proof == null) throw new TenantLifecycleFenceException("跨企业写锁来源缺失");
        proof.requireCurrent();
        var codes = proof.tenantCodes();
        if (codes.size() != 2 || codes.get(0).equals(codes.get(1))) {
            throw new TenantLifecycleFenceException("跨企业写锁双方无效");
        }
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            if (synchronization instanceof LockReleaseSynchronization existing && existing.owner == this) {
                throw new TenantLifecycleFenceException("跨企业写锁必须在原事务首次取得JVM锁");
            }
        }
        var ready = new java.util.concurrent.atomic.AtomicBoolean();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void beforeCommit(boolean readOnly) {
                if (readOnly || !ready.get()) throw new TenantLifecycleFenceException("跨企业双边写锁未完整取得");
            }
        });
        String first = codes.get(0), second = codes.get(1);
        int firstStripe = first.hashCode() & (STRIPE_COUNT - 1);
        int secondStripe = second.hashCode() & (STRIPE_COUNT - 1);
        if (firstStripe == secondStripe) {
            ReentrantLock lock = locks[firstStripe];
            requireCurrentTransactionOwnsHeldStripe(lock);
            lock.lock();
            boolean registered = false;
            try {
                TransactionSynchronizationManager.registerSynchronization(
                    new LockReleaseSynchronization(this, first, second, lock, true));
                registered = true;
            } finally {
                if (!registered) lock.unlock();
            }
        } else if (firstStripe < secondStripe) {
            lock(first, true); lock(second, true);
        } else {
            lock(second, true); lock(first, true);
        }
        proof.requireCurrent();
        ready.set(true);
    }
    private void lock(String tenantCode, boolean exclusiveLifecycle) {
        TenantCodeValidator.requireValid(tenantCode);
        requireActualTransaction();

        if (currentSynchronization(tenantCode) != null) {
            return;
        }

        ReentrantLock lock = lockFor(tenantCode);
        // Spring 挂起 REQUIRED 外层事务时会挂起外层同步列表，但当前线程仍持有
        // ReentrantLock。仅当当前事务已经登记了同一条带的其它租户业务键时，
        // 才允许同一事务对条带进行一次必要的可重入获取。
        requireCurrentTransactionOwnsHeldStripe(lock);

        lock.lock();
        boolean registered = false;
        try {
            TransactionSynchronizationManager.registerSynchronization(
                new LockReleaseSynchronization(this, tenantCode, lock, exclusiveLifecycle)
            );
            registered = true;
        } finally {
            if (!registered) {
                lock.unlock();
            }
        }
    }

    private void requireCurrentTransactionOwnsHeldStripe(ReentrantLock lock) {
        if (lock.isHeldByCurrentThread() && currentSynchronizationForLock(lock) == null) {
            throw new TenantLifecycleFenceException("当前线程已持有其他事务的租户写入锁");
        }
    }

    private ReentrantLock lockFor(String tenantCode) {
        return locks[tenantCode.hashCode() & (STRIPE_COUNT - 1)];
    }

    void requireLifecycleReleased(String tenantCode) {
        if (lockFor(tenantCode).isHeldByCurrentThread()) {
            throw new TenantLifecycleFenceException("企业生命周期写入锁尚未释放");
        }
    }

    /** 独立审计收尾前不能仍有原业务或其外层事务持有的任何企业锁。 */
    public void requireCurrentThreadReleased() {
        for (ReentrantLock lock : locks) {
            if (lock.isHeldByCurrentThread()) {
                throw new TenantLifecycleFenceException("企业生命周期写入锁尚未释放");
            }
        }
    }

    private LockReleaseSynchronization currentSynchronization(String tenantCode) {
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            if (synchronization instanceof LockReleaseSynchronization release
                && release.owner == this
                && release.matches(tenantCode)) {
                return release;
            }
        }
        return null;
    }

    private LockReleaseSynchronization currentSynchronizationForLock(ReentrantLock lock) {
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            if (synchronization instanceof LockReleaseSynchronization release
                && release.owner == this
                && release.lock == lock) {
                return release;
            }
        }
        return null;
    }

    private void requireActualTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new TenantLifecycleFenceException("租户写入锁必须在实际 Spring 事务中获取");
        }
    }

    private static final class LockReleaseSynchronization implements TransactionSynchronization {
        private final TenantTransactionWriteLock owner;
        private final String businessKey;
        private final String secondBusinessKey;
        private final ReentrantLock lock;
        private final boolean exclusiveLifecycle;

        private LockReleaseSynchronization(
            TenantTransactionWriteLock owner, String businessKey, ReentrantLock lock, boolean exclusiveLifecycle
        ) {
            this(owner, businessKey, null, lock, exclusiveLifecycle);
        }

        private LockReleaseSynchronization(
            TenantTransactionWriteLock owner, String businessKey, String secondBusinessKey,
            ReentrantLock lock, boolean exclusiveLifecycle
        ) {
            this.owner = owner;
            this.businessKey = businessKey;
            this.secondBusinessKey = secondBusinessKey;
            this.lock = lock;
            this.exclusiveLifecycle = exclusiveLifecycle;
        }

        private boolean matches(String tenantCode) {
            return businessKey.equals(tenantCode) || java.util.Objects.equals(secondBusinessKey, tenantCode);
        }

        @Override
        public int getOrder() {
            // 先让内存仓储恢复，再解锁；仍早于回滚事件的新事务回调。
            return Ordered.HIGHEST_PRECEDENCE + 1;
        }

        @Override
        public void afterCompletion(int status) {
            lock.unlock();
        }
    }
}
