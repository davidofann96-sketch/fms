package com.fms.initialbalance;

import java.util.List;
import java.util.Optional;

public interface InitialBalanceRepository {
    InitialBalanceRecord save(InitialBalanceRecord record);

    Optional<InitialBalanceRecord> find(String tenantCode, int year, String periodId, String subjectCode);

    List<InitialBalanceRecord> findByTenantYearAndPeriod(String tenantCode, int year, String periodId);

    void delete(String tenantCode, int year, String periodId, String subjectCode);

    void clearTenantYearAndPeriod(String tenantCode, int year, String periodId);

    boolean isSealed(String tenantCode, int year);

    void seal(String tenantCode, int year);

    void unseal(String tenantCode, int year);

    boolean isTrialed(String tenantCode, int year);

    void markTrialed(String tenantCode, int year, boolean balanced);

    void clearTrial(String tenantCode, int year);

    boolean hasData(String tenantCode);

    void clear();
}
