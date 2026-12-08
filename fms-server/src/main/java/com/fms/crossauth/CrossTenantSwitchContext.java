package com.fms.crossauth;

import java.util.Set;

public record CrossTenantSwitchContext(
    long authorizationId,
    String sourceTenantCode,
    String targetTenantCode,
    long userId,
    Set<CrossTenantPermission> permissions
) {
}
