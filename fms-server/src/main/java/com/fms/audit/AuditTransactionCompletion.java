package com.fms.audit;

import com.fms.tenant.TenantLifecycleFenceException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 事务回调只保存真实完成结果，审计调用方在退出事务后决定是否交付。 */
final class AuditTransactionCompletion implements TransactionSynchronization {
    private int outcome = STATUS_UNKNOWN;

    void observe() {
        TransactionSynchronizationManager.registerSynchronization(this);
    }

    @Override
    public void afterCompletion(int status) {
        outcome = status;
    }

    boolean rolledBack() {
        return outcome == STATUS_ROLLED_BACK;
    }

    boolean finished() {
        return outcome == STATUS_COMMITTED || rolledBack();
    }

    void requireCommitted() {
        if (outcome != STATUS_COMMITTED) throw new TenantLifecycleFenceException("审计事务提交结果未确认");
    }
}
