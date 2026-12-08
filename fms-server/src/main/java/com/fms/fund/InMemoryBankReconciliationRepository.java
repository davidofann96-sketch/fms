package com.fms.fund;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!test")
public class InMemoryBankReconciliationRepository implements BankReconciliationRepository {
    private final AtomicLong reconciliationId = new AtomicLong(1);
    private final AtomicLong statementLineId = new AtomicLong(1);
    private final Map<Long, BankReconciliation> reconciliations = new ConcurrentHashMap<>();

    @Override
    public long nextReconciliationId() {
        return reconciliationId.getAndIncrement();
    }

    @Override
    public long nextStatementLineId() {
        return statementLineId.getAndIncrement();
    }

    @Override
    public BankReconciliation save(BankReconciliation reconciliation) {
        reconciliationId.accumulateAndGet(reconciliation.reconciliationId() + 1, Math::max);
        if (reconciliation.statementLines() != null) {
            reconciliation.statementLines().stream()
                .mapToLong(BankStatementLine::statementLineId)
                .max()
                .ifPresent(max -> statementLineId.accumulateAndGet(max + 1, Math::max));
        }
        reconciliations.put(reconciliation.reconciliationId(), reconciliation);
        return reconciliation;
    }

    @Override
    public Optional<BankReconciliation> findById(long reconciliationId) {
        return Optional.ofNullable(reconciliations.get(reconciliationId));
    }

    @Override
    public List<BankReconciliation> findByTenant(String tenantCode) {
        return new ArrayList<>(reconciliations.values()).stream()
            .filter(item -> item.tenantCode().equals(tenantCode))
            .toList();
    }
}
