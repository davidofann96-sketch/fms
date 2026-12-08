package com.fms.report;

record FinancialReportSnapshotRow(
    String snapshotId,
    Integer year,
    Integer month,
    String reportType,
    String status,
    String templateCode,
    String templateName,
    String templateVersion,
    String periodType,
    String periodLabel,
    Integer periodStartMonth,
    Integer periodEndMonth,
    String generationMethod,
    String dataBasis,
    String preparedBy,
    String reviewedBy,
    String responsiblePerson,
    String visibleColumnsJson,
    String rowsJson,
    String validationJson,
    String contentSha256
) {
}
