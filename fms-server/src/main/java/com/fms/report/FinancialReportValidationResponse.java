package com.fms.report;

import java.util.List;

public record FinancialReportValidationResponse(
    boolean balanced,
    List<String> blockingItems,
    List<String> reminders
) {
}
