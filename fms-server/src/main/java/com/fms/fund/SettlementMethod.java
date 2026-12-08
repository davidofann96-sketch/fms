package com.fms.fund;

import java.time.LocalDateTime;

public record SettlementMethod(
    long methodId,
    String tenantCode,
    String methodCode,
    String methodName,
    boolean systemPreset,
    boolean enabled,
    LocalDateTime createdAt,
    LocalDateTime updatedAt,
    long revision
) {
    public SettlementMethod(long methodId, String tenantCode, String methodCode, String methodName,
        boolean systemPreset, boolean enabled, LocalDateTime createdAt, LocalDateTime updatedAt) {
        this(methodId, tenantCode, methodCode, methodName, systemPreset, enabled, createdAt, updatedAt, 1);
    }
}
