package com.fms.crossauth;

import java.util.List;

public record CrossTenantSwitchResponse(
    String accessToken,
    long expiresInSeconds,
    String activeTenantCode,
    List<String> permissions
) {
}
