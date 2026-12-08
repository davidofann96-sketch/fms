package com.fms.fund;

import com.fms.persistence.JdbcJsonStateStore;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("test")
class JdbcBankReconciliationRepository extends InMemoryBankReconciliationRepository {
    private static final String NS = "bank-reconciliation";
    private final JdbcJsonStateStore store;

    JdbcBankReconciliationRepository(JdbcJsonStateStore store) {
        this.store = store;
    }

    @Override
    public synchronized BankReconciliation save(BankReconciliation reconciliation) {
        BankReconciliation saved = super.save(reconciliation);
        store.save(NS, Long.toString(reconciliation.reconciliationId()), saved);
        return saved;
    }
}
