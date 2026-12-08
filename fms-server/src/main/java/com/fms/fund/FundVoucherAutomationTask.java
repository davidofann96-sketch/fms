package com.fms.fund;

import java.time.LocalDateTime;
import java.util.List;

public record FundVoucherAutomationTask(long taskId, String tenantCode, int year, int month, String triggerSource,
    String operator, String status, int successCount, int failureCount, List<FundVoucherAutomationItem> items,
    LocalDateTime startedAt, LocalDateTime finishedAt) {
    public FundVoucherAutomationTask { if (items != null) items = List.copyOf(items); }
}
