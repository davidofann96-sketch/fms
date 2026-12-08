package com.fms.report;

import java.util.List;
import java.util.Optional;

interface FinancialReportSnapshotRepository {
    FinancialReportResponse save(FinancialReportResponse report);

    Optional<FinancialReportResponse> find(String snapshotId);

    Optional<FinancialReportResponse> findActive(String tenantCode, int year, int month, String reportType);

    Optional<FinancialReportResponse> findActive(
        String tenantCode, int year, int month, String reportType, String periodType, String templateCode
    );

    List<FinancialReportResponse> findByPeriod(String tenantCode, int year, int month);

    List<FinancialReportResponse> findByYear(String tenantCode, int year);

    FinancialReportResponse updateStatus(String snapshotId, String status);

    FinancialReportResponse replace(FinancialReportResponse report);

    boolean hasLockedSnapshot(String tenantCode, int year, int month);

    void markPeriodVoided(String tenantCode, int year, int month);

    boolean existsByTemplate(String tenantCode, String templateCode);

    /** 是否存在该租户的任一正式报表快照；查询必须限定 tenantCode。 */
    boolean existsByTenant(String tenantCode);
}
