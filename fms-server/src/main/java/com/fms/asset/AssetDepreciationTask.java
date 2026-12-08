package com.fms.asset;

import java.time.LocalDateTime;
import java.util.List;

public record AssetDepreciationTask(
    long taskId,
    String tenantCode,
    int year,
    int month,
    String idempotencyKey,
    String triggerSource,
    String operator,
    String status,
    List<String> blockers,
    Long batchId,
    Long voucherId,
    String voucherInternalNo,
    LocalDateTime startedAt,
    LocalDateTime finishedAt
) {
    public AssetDepreciationTask {
        blockers = blockers == null ? List.of() : List.copyOf(blockers);
    }
}
