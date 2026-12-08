package com.fms.initialbalance;

import com.fms.persistence.JdbcJsonStateStore;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

/** test profile 下期初余额及年度试算/封存状态的持久化仓储。 */
@Repository
@Profile("test")
class JdbcInitialBalanceRepository extends InMemoryInitialBalanceRepository {
    private static final String RECORDS_NAMESPACE = "initial-balance-records";
    private static final String SEALED_YEARS_NAMESPACE = "initial-balance-sealed-years";
    private static final String TRIALED_YEARS_NAMESPACE = "initial-balance-trialed-years";

    private final JdbcJsonStateStore stateStore;

    JdbcInitialBalanceRepository(JdbcJsonStateStore stateStore) {
        this.stateStore = stateStore;
    }

    @Override
    public synchronized InitialBalanceRecord save(InitialBalanceRecord record) {
        stateStore.save(RECORDS_NAMESPACE, recordKey(record), record);
        return super.save(record);
    }

    @Override
    public synchronized Optional<InitialBalanceRecord> find(
        String tenantCode, int year, String periodId, String subjectCode
    ) {
        return stateStore.loadByKey(
            RECORDS_NAMESPACE,
            recordKey(tenantCode, year, periodId, subjectCode),
            InitialBalanceRecord.class
        );
    }

    @Override
    public synchronized List<InitialBalanceRecord> findByTenantYearAndPeriod(
        String tenantCode, int year, String periodId
    ) {
        return stateStore.loadByTenant(RECORDS_NAMESPACE, tenantCode, InitialBalanceRecord.class).stream()
            .filter(record -> record.year() == year)
            .filter(record -> record.periodId().equals(periodId))
            .sorted(Comparator.comparing(InitialBalanceRecord::subjectCode))
            .toList();
    }

    @Override
    public synchronized void delete(
        String tenantCode, int year, String periodId, String subjectCode
    ) {
        stateStore.delete(RECORDS_NAMESPACE, recordKey(tenantCode, year, periodId, subjectCode));
        super.delete(tenantCode, year, periodId, subjectCode);
    }

    @Override
    public synchronized void clearTenantYearAndPeriod(String tenantCode, int year, String periodId) {
        stateStore.deleteByJsonFields(
            RECORDS_NAMESPACE,
            Map.of(
                "tenantCode", tenantCode,
                "year", year,
                "periodId", periodId
            )
        );
        super.clearTenantYearAndPeriod(tenantCode, year, periodId);
    }

    @Override
    public synchronized boolean isSealed(String tenantCode, int year) {
        return stateStore.loadByKey(SEALED_YEARS_NAMESPACE, yearKey(tenantCode, year), SealedYearState.class)
            .map(SealedYearState::sealed)
            .orElse(false);
    }

    @Override
    public synchronized void seal(String tenantCode, int year) {
        stateStore.save(SEALED_YEARS_NAMESPACE, yearKey(tenantCode, year), new SealedYearState(tenantCode, year, true));
        super.seal(tenantCode, year);
    }

    @Override
    public synchronized void unseal(String tenantCode, int year) {
        stateStore.save(SEALED_YEARS_NAMESPACE, yearKey(tenantCode, year), new SealedYearState(tenantCode, year, false));
        super.unseal(tenantCode, year);
    }

    @Override
    public synchronized void markTrialed(String tenantCode, int year, boolean balanced) {
        stateStore.save(
            TRIALED_YEARS_NAMESPACE,
            yearKey(tenantCode, year),
            new TrialedYearState(tenantCode, year, balanced)
        );
        super.markTrialed(tenantCode, year, balanced);
    }

    @Override
    public synchronized boolean isTrialed(String tenantCode, int year) {
        return stateStore.loadByKey(TRIALED_YEARS_NAMESPACE, yearKey(tenantCode, year), TrialedYearState.class)
            .map(TrialedYearState::balanced)
            .orElse(false);
    }

    @Override
    public synchronized void clearTrial(String tenantCode, int year) {
        stateStore.delete(TRIALED_YEARS_NAMESPACE, yearKey(tenantCode, year));
        super.clearTrial(tenantCode, year);
    }

    @Override
    public synchronized boolean hasData(String tenantCode) {
        return !stateStore.loadByTenant(RECORDS_NAMESPACE, tenantCode, InitialBalanceRecord.class).isEmpty();
    }

    @Override
    public synchronized void clear() {
        throw new UnsupportedOperationException("期初余额 JDBC 仓储禁止无租户全局清理");
    }

    private String recordKey(InitialBalanceRecord record) {
        return recordKey(record.tenantCode(), record.year(), record.periodId(), record.subjectCode());
    }

    private String recordKey(String tenantCode, int year, String periodId, String subjectCode) {
        return tenantCode + ":" + year + ":" + periodId + ":" + subjectCode;
    }

    private String yearKey(String tenantCode, int year) {
        return tenantCode + ":" + year;
    }

    private record SealedYearState(String tenantCode, int year, boolean sealed) {}

    private record TrialedYearState(String tenantCode, int year, boolean balanced) {}
}
