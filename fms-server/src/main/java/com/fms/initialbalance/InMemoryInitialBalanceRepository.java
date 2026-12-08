package com.fms.initialbalance;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Repository
@Profile("!test")
class InMemoryInitialBalanceRepository implements InitialBalanceRepository {
    private final Map<String, InitialBalanceRecord> records = new LinkedHashMap<>();
    private final Map<String, Boolean> sealedYears = new LinkedHashMap<>();
    private final Map<String, Boolean> trialedYears = new LinkedHashMap<>();

    @Override
    public synchronized InitialBalanceRecord save(InitialBalanceRecord record) {
        String recordKey = key(record.tenantCode(), record.year(), record.periodId(), record.subjectCode());
        rememberRecordBefore(recordKey);
        records.put(recordKey, record);
        return record;
    }

    @Override
    public synchronized Optional<InitialBalanceRecord> find(String tenantCode, int year, String periodId, String subjectCode) {
        return Optional.ofNullable(records.get(key(tenantCode, year, periodId, subjectCode)));
    }

    @Override
    public synchronized List<InitialBalanceRecord> findByTenantYearAndPeriod(String tenantCode, int year, String periodId) {
        return records.values().stream()
            .filter(record -> record.tenantCode().equals(tenantCode)
                && record.year() == year
                && record.periodId().equals(periodId))
            .sorted(Comparator.comparing(InitialBalanceRecord::subjectCode))
            .toList();
    }

    @Override
    public synchronized void delete(String tenantCode, int year, String periodId, String subjectCode) {
        String recordKey = key(tenantCode, year, periodId, subjectCode);
        rememberRecordBefore(recordKey);
        records.remove(recordKey);
    }

    @Override
    public synchronized void clearTenantYearAndPeriod(String tenantCode, int year, String periodId) {
        records.entrySet().removeIf(entry -> {
            InitialBalanceRecord record = entry.getValue();
            boolean matches = record.tenantCode().equals(tenantCode)
                && record.year() == year
                && record.periodId().equals(periodId);
            if (matches) {
                rememberRecordBefore(entry.getKey());
            }
            return matches;
        });
    }

    @Override
    public synchronized boolean isSealed(String tenantCode, int year) {
        return sealedYears.getOrDefault(yearKey(tenantCode, year), false);
    }

    @Override
    public synchronized void seal(String tenantCode, int year) {
        String yearKey = yearKey(tenantCode, year);
        rememberSealedBefore(yearKey);
        sealedYears.put(yearKey, true);
    }

    @Override
    public synchronized void unseal(String tenantCode, int year) {
        String yearKey = yearKey(tenantCode, year);
        rememberSealedBefore(yearKey);
        sealedYears.put(yearKey, false);
    }

    @Override
    public synchronized boolean isTrialed(String tenantCode, int year) {
        return trialedYears.getOrDefault(yearKey(tenantCode, year), false);
    }

    @Override
    public synchronized void markTrialed(String tenantCode, int year, boolean balanced) {
        String yearKey = yearKey(tenantCode, year);
        rememberTrialedBefore(yearKey);
        trialedYears.put(yearKey, balanced);
    }

    @Override
    public synchronized void clearTrial(String tenantCode, int year) {
        String yearKey = yearKey(tenantCode, year);
        rememberTrialedBefore(yearKey);
        trialedYears.remove(yearKey);
    }

    @Override
    public synchronized boolean hasData(String tenantCode) {
        return records.values().stream().anyMatch(record -> record.tenantCode().equals(tenantCode));
    }

    @Override
    public synchronized void clear() {
        records.clear();
        sealedYears.clear();
        trialedYears.clear();
    }

    private String key(String tenantCode, int year, String periodId, String subjectCode) {
        return tenantCode + ":" + year + ":" + periodId + ":" + subjectCode;
    }

    private String yearKey(String tenantCode, int year) {
        return tenantCode + ":" + year;
    }

    private void rememberRecordBefore(String recordKey) {
        rollbackContext().ifPresent(context ->
            context.records.putIfAbsent(recordKey, Optional.ofNullable(records.get(recordKey))));
    }

    private void rememberSealedBefore(String yearKey) {
        rollbackContext().ifPresent(context ->
            context.sealedYears.putIfAbsent(yearKey, Optional.ofNullable(sealedYears.get(yearKey))));
    }

    private void rememberTrialedBefore(String yearKey) {
        rollbackContext().ifPresent(context ->
            context.trialedYears.putIfAbsent(yearKey, Optional.ofNullable(trialedYears.get(yearKey))));
    }

    private Optional<RollbackContext> rollbackContext() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()) {
            return Optional.empty();
        }
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            if (synchronization instanceof RollbackSynchronization registered && registered.owner == this) {
                return Optional.of(registered.context);
            }
        }
        RollbackContext context = new RollbackContext();
        TransactionSynchronizationManager.registerSynchronization(new RollbackSynchronization(this, context));
        return Optional.of(context);
    }

    private static final class RollbackContext {
        private final Map<String, Optional<InitialBalanceRecord>> records = new HashMap<>();
        private final Map<String, Optional<Boolean>> sealedYears = new HashMap<>();
        private final Map<String, Optional<Boolean>> trialedYears = new HashMap<>();
    }

    private static final class RollbackSynchronization implements TransactionSynchronization {
        private final InMemoryInitialBalanceRepository owner;
        private final RollbackContext context;

        private RollbackSynchronization(InMemoryInitialBalanceRepository owner, RollbackContext context) {
            this.owner = owner;
            this.context = context;
        }

        @Override
        public void afterCompletion(int status) {
            if (status != STATUS_ROLLED_BACK && status != STATUS_UNKNOWN) {
                return;
            }
            synchronized (owner) {
                context.records.forEach((key, before) -> before.ifPresentOrElse(
                    value -> owner.records.put(key, value),
                    () -> owner.records.remove(key)
                ));
                context.sealedYears.forEach((key, before) -> before.ifPresentOrElse(
                    value -> owner.sealedYears.put(key, value),
                    () -> owner.sealedYears.remove(key)
                ));
                context.trialedYears.forEach((key, before) -> before.ifPresentOrElse(
                    value -> owner.trialedYears.put(key, value),
                    () -> owner.trialedYears.remove(key)
                ));
            }
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }
    }
}
