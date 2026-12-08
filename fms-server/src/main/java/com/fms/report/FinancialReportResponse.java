package com.fms.report;

import java.util.List;

public record FinancialReportResponse(
    String snapshotId,
    String tenantCode,
    int year,
    int month,
    String reportType,
    String status,
    String templateCode,
    String templateName,
    List<FinancialReportRowResponse> rows,
    FinancialReportValidationResponse validation,
    String periodType,
    String periodLabel,
    String templateVersion,
    int periodStartMonth,
    int periodEndMonth,
    String generationMethod,
    String dataBasis,
    String preparedBy,
    String reviewedBy,
    String responsiblePerson,
    List<String> visibleColumns
) {
    public FinancialReportResponse(
        String snapshotId, String tenantCode, int year, int month, String reportType, String status,
        String templateCode, String templateName, List<FinancialReportRowResponse> rows,
        FinancialReportValidationResponse validation, String periodType, String periodLabel, String templateVersion,
        int periodStartMonth, int periodEndMonth, String generationMethod, String dataBasis
    ) {
        this(snapshotId, tenantCode, year, month, reportType, status, templateCode, templateName, rows, validation,
            periodType, periodLabel, templateVersion, periodStartMonth, periodEndMonth, generationMethod, dataBasis,
            null, null, "", List.of());
    }
    public FinancialReportResponse(
        String snapshotId,
        String tenantCode,
        int year,
        int month,
        String reportType,
        String status,
        String templateCode,
        String templateName,
        List<FinancialReportRowResponse> rows,
        FinancialReportValidationResponse validation,
        String periodType,
        String periodLabel
    ) {
        this(
            snapshotId, tenantCode, year, month, reportType, status, templateCode, templateName,
            rows, validation, periodType, periodLabel, null,
            periodStartMonth(periodType, month), month, null, "FORMAL_POSTED_ONLY"
        );
    }

    public FinancialReportResponse(
        String snapshotId,
        String tenantCode,
        int year,
        int month,
        String reportType,
        String status,
        String templateCode,
        String templateName,
        List<FinancialReportRowResponse> rows,
        FinancialReportValidationResponse validation
    ) {
        this(snapshotId, tenantCode, year, month, reportType, status, templateCode, templateName, rows, validation, "MONTH", month + "\u6708");
    }

    public FinancialReportResponse(
        String snapshotId,
        String tenantCode,
        int year,
        int month,
        String reportType,
        String status,
        List<FinancialReportRowResponse> rows,
        FinancialReportValidationResponse validation
    ) {
        this(snapshotId, tenantCode, year, month, reportType, status, null, null, rows, validation);
    }

    public FinancialReportResponse withoutSnapshot() {
        return new FinancialReportResponse(null, tenantCode, year, month, reportType, status, templateCode, templateName, rows, validation, periodType, periodLabel, templateVersion, periodStartMonth, periodEndMonth, generationMethod, dataBasis, preparedBy, reviewedBy, "", visibleColumns);
    }

    public FinancialReportResponse asSnapshot(String snapshotId, String status) {
        return new FinancialReportResponse(snapshotId, tenantCode, year, month, reportType, status, templateCode, templateName, rows, validation, periodType, periodLabel, templateVersion, periodStartMonth, periodEndMonth, generationMethod, dataBasis, preparedBy, reviewedBy, "", visibleColumns);
    }

    public FinancialReportResponse withStatus(String status) {
        return new FinancialReportResponse(snapshotId, tenantCode, year, month, reportType, status, templateCode, templateName, rows, validation, periodType, periodLabel, templateVersion, periodStartMonth, periodEndMonth, generationMethod, dataBasis, preparedBy, reviewedBy, "", visibleColumns);
    }

    public FinancialReportResponse withPeriod(String periodType, String periodLabel) {
        return new FinancialReportResponse(snapshotId, tenantCode, year, month, reportType, status, templateCode, templateName, rows, validation, periodType, periodLabel, templateVersion, periodStartMonth(periodType, month), month, generationMethod, dataBasis, preparedBy, reviewedBy, "", visibleColumns);
    }

    public FinancialReportResponse withTemplateVersion(String templateVersion) {
        return new FinancialReportResponse(snapshotId, tenantCode, year, month, reportType, status, templateCode, templateName, rows, validation, periodType, periodLabel, templateVersion, periodStartMonth, periodEndMonth, generationMethod, dataBasis, preparedBy, reviewedBy, "", visibleColumns);
    }

    public FinancialReportResponse withGenerationMethod(String generationMethod) {
        return new FinancialReportResponse(snapshotId, tenantCode, year, month, reportType, status, templateCode, templateName, rows, validation, periodType, periodLabel, templateVersion, periodStartMonth, periodEndMonth, generationMethod, dataBasis, preparedBy, reviewedBy, "", visibleColumns);
    }

    public FinancialReportResponse withSignatures(String preparedBy, String reviewedBy) {
        return new FinancialReportResponse(snapshotId, tenantCode, year, month, reportType, status, templateCode, templateName,
            rows, validation, periodType, periodLabel, templateVersion, periodStartMonth, periodEndMonth, generationMethod,
            dataBasis, preparedBy, reviewedBy, "", visibleColumns);
    }

    public FinancialReportResponse withVisibleColumns(List<String> columns) {
        return new FinancialReportResponse(snapshotId, tenantCode, year, month, reportType, status, templateCode, templateName,
            rows, validation, periodType, periodLabel, templateVersion, periodStartMonth, periodEndMonth, generationMethod,
            dataBasis, preparedBy, reviewedBy, responsiblePerson, columns == null ? List.of() : List.copyOf(columns));
    }

    public FinancialReportResponse withRowsAndValidation(
        List<FinancialReportRowResponse> importedRows,
        FinancialReportValidationResponse importedValidation
    ) {
        return new FinancialReportResponse(snapshotId, tenantCode, year, month, reportType, status, templateCode, templateName,
            importedRows, importedValidation, periodType, periodLabel, templateVersion, periodStartMonth, periodEndMonth,
            generationMethod, dataBasis, preparedBy, reviewedBy, "", visibleColumns);
    }

    private static int periodStartMonth(String periodType, int endMonth) {
        String normalized = periodType == null ? "MONTH" : periodType.trim().toUpperCase();
        return switch (normalized) {
            case "QUARTER" -> ((endMonth - 1) / 3) * 3 + 1;
            case "HALF_YEAR" -> endMonth <= 6 ? 1 : 7;
            case "YEAR" -> 1;
            default -> endMonth;
        };
    }
}
