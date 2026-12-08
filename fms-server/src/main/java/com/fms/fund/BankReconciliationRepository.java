package com.fms.fund;

import java.util.List;
import java.util.Optional;

public interface BankReconciliationRepository {
    long nextReconciliationId();

    long nextStatementLineId();

    BankReconciliation save(BankReconciliation reconciliation);

    Optional<BankReconciliation> findById(long reconciliationId);

    List<BankReconciliation> findByTenant(String tenantCode);
}
