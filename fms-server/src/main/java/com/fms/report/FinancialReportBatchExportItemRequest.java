package com.fms.report;

public record FinancialReportBatchExportItemRequest(
    String snapshotId,
    int year,
    int month,
    String periodType,
    String templateCode
) {
}
