package com.fms.voucher;

import java.time.LocalDateTime;

record VoucherSummaryRecord(
    long summaryId,
    String tenantCode,
    String category,
    String summaryText,
    int usageCount,
    boolean enabled,
    LocalDateTime updatedAt
) {
    VoucherSummaryResponse toResponse() {
        return new VoucherSummaryResponse(summaryId, tenantCode, category, summaryText, usageCount, enabled, updatedAt);
    }

    VoucherSummaryRecord used() {
        return new VoucherSummaryRecord(summaryId, tenantCode, category, summaryText, usageCount + 1, enabled, LocalDateTime.now());
    }

    VoucherSummaryRecord withEnabled(boolean nextEnabled) {
        return new VoucherSummaryRecord(summaryId, tenantCode, category, summaryText, usageCount, nextEnabled, LocalDateTime.now());
    }

    VoucherSummaryRecord withContent(String nextCategory, String nextSummaryText) {
        return new VoucherSummaryRecord(summaryId, tenantCode, nextCategory, nextSummaryText, usageCount, enabled, LocalDateTime.now());
    }
}
