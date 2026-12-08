package com.fms.voucher;

import java.time.LocalDateTime;

public record VoucherSummaryResponse(
    long summaryId,
    String tenantCode,
    String category,
    String summaryText,
    int usageCount,
    boolean enabled,
    LocalDateTime updatedAt
) {
}
