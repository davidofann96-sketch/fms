package com.fms.report;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("test")
class JdbcFinancialReportSnapshotRepository implements FinancialReportSnapshotRepository {
    private static final String GENERATED_STATUS = "已生成";
    private static final String LOCKED_STATUS = "已锁定";
    private static final String VOIDED_STATUS = "已作废";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    JdbcFinancialReportSnapshotRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public synchronized FinancialReportResponse save(FinancialReportResponse report) {
        String snapshotId = snapshotId(report);
        FinancialReportResponse saved = report.asSnapshot(snapshotId, GENERATED_STATUS);
        upsert(saved);
        return saved;
    }

    @Override
    public Optional<FinancialReportResponse> find(String snapshotId) {
        return jdbcTemplate.query("SELECT snapshot_json FROM fms_financial_report_snapshot WHERE snapshot_id=?", (rs, rowNum) -> read(rs.getString(1)), snapshotId)
            .stream().findFirst();
    }

    @Override
    public Optional<FinancialReportResponse> findActive(String tenantCode, int year, int month, String reportType) {
        return findActive(tenantCode, year, month, reportType, "MONTH", null);
    }

    @Override
    public Optional<FinancialReportResponse> findActive(
        String tenantCode, int year, int month, String reportType, String periodType, String templateCode
    ) {
        return jdbcTemplate.query("""
            SELECT snapshot_json FROM fms_financial_report_snapshot
            WHERE tenant_code=? AND fiscal_year=? AND fiscal_month=? AND report_type=? AND status<>?
            ORDER BY updated_at DESC
            """, (rs, rowNum) -> read(rs.getString(1)), tenantCode, year, month, reportType, VOIDED_STATUS).stream()
            .filter(report -> periodType == null || periodType.equalsIgnoreCase(report.periodType()))
            .filter(report -> templateCode == null || templateCode.isBlank() || templateCode.equals(report.templateCode()))
            .findFirst();
    }

    @Override
    public List<FinancialReportResponse> findByPeriod(String tenantCode, int year, int month) {
        return jdbcTemplate.query("""
            SELECT snapshot_json FROM fms_financial_report_snapshot
            WHERE tenant_code=? AND fiscal_year=? AND fiscal_month=? ORDER BY report_type
            """, (rs, rowNum) -> read(rs.getString(1)), tenantCode, year, month);
    }

    @Override
    public List<FinancialReportResponse> findByYear(String tenantCode, int year) {
        return jdbcTemplate.query("""
            SELECT snapshot_json FROM fms_financial_report_snapshot
            WHERE tenant_code=? AND fiscal_year=? ORDER BY fiscal_month, report_type
            """, (rs, rowNum) -> read(rs.getString(1)), tenantCode, year);
    }

    @Override
    public synchronized FinancialReportResponse updateStatus(String snapshotId, String status) {
        FinancialReportResponse updated = find(snapshotId).orElseThrow().withStatus(status);
        upsert(updated);
        return updated;
    }

    @Override
    public synchronized FinancialReportResponse replace(FinancialReportResponse report) {
        upsert(report);
        return report;
    }

    @Override
    public boolean hasLockedSnapshot(String tenantCode, int year, int month) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM fms_financial_report_snapshot
            WHERE tenant_code=? AND fiscal_year=? AND fiscal_month=? AND status=?
            """, Integer.class, tenantCode, year, month, LOCKED_STATUS);
        return count != null && count > 0;
    }

    @Override
    public synchronized void markPeriodVoided(String tenantCode, int year, int month) {
        findByPeriod(tenantCode, year, month).forEach(report -> upsert(report.withStatus(VOIDED_STATUS)));
    }

    @Override
    public synchronized boolean existsByTemplate(String tenantCode, String templateCode) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM fms_financial_report_snapshot
            WHERE tenant_code=? AND JSON_UNQUOTE(JSON_EXTRACT(snapshot_json, '$.templateCode'))=?
            """, Integer.class, tenantCode, templateCode);
        return count != null && count > 0;
    }

    @Override
    public boolean existsByTenant(String tenantCode) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM fms_financial_report_snapshot
            WHERE tenant_code=?
            """, Integer.class, tenantCode);
        return count != null && count > 0;
    }

    private void upsert(FinancialReportResponse report) {
        jdbcTemplate.update("""
            INSERT INTO fms_financial_report_snapshot
            (snapshot_id, tenant_code, fiscal_year, fiscal_month, report_type, status, snapshot_json, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, NOW())
            ON DUPLICATE KEY UPDATE status=VALUES(status), snapshot_json=VALUES(snapshot_json), updated_at=NOW()
            """, report.snapshotId(), report.tenantCode(), report.year(), report.month(), report.reportType(), report.status(), write(report));
    }

    private FinancialReportResponse read(String json) {
        try {
            return objectMapper.readValue(json, FinancialReportResponse.class);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("正式报表快照无法读取", exception);
        }
    }

    private String write(FinancialReportResponse report) {
        try {
            return objectMapper.writeValueAsString(report);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("正式报表快照无法保存", exception);
        }
    }

    private String snapshotId(FinancialReportResponse report) {
        String identity = report.reportType() + "|" + report.periodType() + "|" + report.templateCode();
        return report.tenantCode() + "-" + report.year() + "-" + String.format("%02d", report.month())
            + "-" + Integer.toHexString(identity.hashCode());
    }
}
