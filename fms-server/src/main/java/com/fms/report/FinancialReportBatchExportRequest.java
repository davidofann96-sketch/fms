package com.fms.report;

import java.util.List;

public record FinancialReportBatchExportRequest(
    String tenantCode,
    String reportKind,
    List<FinancialReportBatchExportItemRequest> items
) {
}
