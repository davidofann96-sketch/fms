package com.fms.report;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!test")
class InMemoryFinancialReportSnapshotRepository implements FinancialReportSnapshotRepository {
    private static final String GENERATED_STATUS = "\u5df2\u751f\u6210";
    private static final String REVIEWED_STATUS = "\u5df2\u590d\u6838";
    private static final String LOCKED_STATUS = "\u5df2\u9501\u5b9a";
    private static final String VOIDED_STATUS = "\u5df2\u4f5c\u5e9f";

    private final Map<String, FinancialReportResponse> snapshots = new LinkedHashMap<>();

    @Override
    public synchronized FinancialReportResponse save(FinancialReportResponse report) {
        String snapshotId = snapshotId(report);
        FinancialReportResponse saved = report.asSnapshot(snapshotId, GENERATED_STATUS);
        snapshots.put(snapshotId, saved);
        return saved;
    }

    @Override
    public synchronized Optional<FinancialReportResponse> find(String snapshotId) {
        return Optional.ofNullable(snapshots.get(snapshotId));
    }

    @Override
    public synchronized Optional<FinancialReportResponse> findActive(String tenantCode, int year, int month, String reportType) {
        return findActive(tenantCode, year, month, reportType, "MONTH", null);
    }

    @Override
    public synchronized Optional<FinancialReportResponse> findActive(
        String tenantCode, int year, int month, String reportType, String periodType, String templateCode
    ) {
        return snapshots.values().stream()
            .filter(report -> report.tenantCode().equals(tenantCode))
            .filter(report -> report.year() == year)
            .filter(report -> report.month() == month)
            .filter(report -> report.reportType().equals(reportType))
            .filter(report -> periodType == null || periodType.equalsIgnoreCase(report.periodType()))
            .filter(report -> templateCode == null || templateCode.isBlank() || templateCode.equals(report.templateCode()))
            .filter(report -> !VOIDED_STATUS.equals(report.status()))
            .findFirst();
    }

    @Override
    public synchronized List<FinancialReportResponse> findByPeriod(String tenantCode, int year, int month) {
        return snapshots.values().stream()
            .filter(report -> report.tenantCode().equals(tenantCode))
            .filter(report -> report.year() == year)
            .filter(report -> report.month() == month)
            .sorted(Comparator.comparing(FinancialReportResponse::reportType)
                .thenComparing(FinancialReportResponse::periodType, Comparator.nullsLast(String::compareTo))
                .thenComparing(FinancialReportResponse::templateCode, Comparator.nullsLast(String::compareTo)))
            .toList();
    }

    @Override
    public synchronized List<FinancialReportResponse> findByYear(String tenantCode, int year) {
        return snapshots.values().stream()
            .filter(report -> report.tenantCode().equals(tenantCode))
            .filter(report -> report.year() == year)
            .sorted(Comparator.comparingInt(FinancialReportResponse::month)
                .thenComparing(FinancialReportResponse::reportType)
                .thenComparing(FinancialReportResponse::periodType, Comparator.nullsLast(String::compareTo)))
            .toList();
    }

    @Override
    public synchronized FinancialReportResponse updateStatus(String snapshotId, String status) {
        FinancialReportResponse current = snapshots.get(snapshotId);
        FinancialReportResponse updated = current.withStatus(status);
        snapshots.put(snapshotId, updated);
        return updated;
    }

    @Override
    public synchronized FinancialReportResponse replace(FinancialReportResponse report) {
        snapshots.put(report.snapshotId(), report);
        return report;
    }

    @Override
    public synchronized boolean hasLockedSnapshot(String tenantCode, int year, int month) {
        return snapshots.values().stream()
            .filter(report -> report.tenantCode().equals(tenantCode))
            .filter(report -> report.year() == year)
            .filter(report -> report.month() == month)
            .anyMatch(report -> LOCKED_STATUS.equals(report.status()));
    }

    @Override
    public synchronized void markPeriodVoided(String tenantCode, int year, int month) {
        List<FinancialReportResponse> updated = new ArrayList<>();
        for (FinancialReportResponse report : snapshots.values()) {
            if (report.tenantCode().equals(tenantCode) && report.year() == year && report.month() == month) {
                updated.add(report.withStatus(VOIDED_STATUS));
            }
        }
        for (FinancialReportResponse report : updated) {
            snapshots.put(report.snapshotId(), report);
        }
    }

    @Override
    public synchronized boolean existsByTemplate(String tenantCode, String templateCode) {
        return snapshots.values().stream().anyMatch(report -> tenantCode.equals(report.tenantCode())
            && templateCode.equals(report.templateCode()));
    }

    @Override
    public synchronized boolean existsByTenant(String tenantCode) {
        return snapshots.values().stream().anyMatch(report -> tenantCode.equals(report.tenantCode()));
    }

    private String snapshotId(FinancialReportResponse report) {
        String identity = report.reportType() + "|" + report.periodType() + "|" + report.templateCode();
        return report.tenantCode() + "-" + report.year() + "-" + String.format("%02d", report.month())
            + "-" + Integer.toHexString(identity.hashCode());
    }
}
