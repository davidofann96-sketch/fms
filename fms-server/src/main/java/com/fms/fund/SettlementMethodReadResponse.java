package com.fms.fund;

import java.time.LocalDateTime;

public record SettlementMethodReadResponse(
    String methodId,
    String tenantCode,
    String methodCode,
    String methodName,
    boolean systemPreset,
    boolean enabled,
    LocalDateTime createdAt,
    LocalDateTime updatedAt,
    String version
) {
    static SettlementMethodReadResponse from(SettlementMethod method) {
        return new SettlementMethodReadResponse(Long.toString(method.methodId()), method.tenantCode(),
            method.methodCode(), method.methodName(), method.systemPreset(), method.enabled(),
            method.createdAt(), method.updatedAt(), Long.toString(method.revision()));
    }
}
