package com.fms.auxiliary;

import java.time.Instant;

public record AuxiliaryTypeResponse(
    String tenantCode,
    String dimCode,
    String dimName,
    String displayName,
    String category,
    boolean preset,
    boolean enabled,
    boolean groupEnabled,
    boolean groupSupported,
    long valueCount,
    boolean used,
    Instant updatedAt,
    String expectedState
) {
    public AuxiliaryTypeResponse(String tenantCode, String dimCode, String dimName, String displayName, String category,
        boolean preset, boolean enabled, boolean groupEnabled, boolean groupSupported, long valueCount, boolean used,
        Instant updatedAt) {
        this(tenantCode, dimCode, dimName, displayName, category, preset, enabled, groupEnabled, groupSupported,
            valueCount, used, updatedAt, null);
    }
}
