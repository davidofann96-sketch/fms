package com.fms.asset;

import java.time.LocalDateTime;

public record AssetDepreciationAutoSetting(
    String tenantCode,
    boolean enabled,
    LocalDateTime updatedAt
) {}
