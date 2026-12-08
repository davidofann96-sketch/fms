package com.fms.crossauth;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

public record CrossTenantAuthorizationResponse(
    long id,
    String authorizationCode,
    String sourceTenantCode,
    String sourceTenantName,
    String targetTenantCode,
    String targetTenantName,
    String direction,
    Set<CrossTenantPermission> permissions,
    List<CrossTenantPermissionScope> permissionScopes,
    LocalDate validFrom,
    LocalDate validUntil,
    String description,
    CrossTenantAuthorizationStatus status,
    String statusReason,
    LocalDateTime createTime,
    LocalDateTime updateTime
) {
    /** 保留旧的八字段构造方式，供历史单元测试和调用方兼容。 */
    public CrossTenantAuthorizationResponse(
        long id,
        String sourceTenantCode,
        String targetTenantCode,
        Set<CrossTenantPermission> permissions,
        LocalDate validFrom,
        LocalDate validUntil,
        String description,
        CrossTenantAuthorizationStatus status
    ) {
        this(
            id,
            "AUTH-" + id,
            sourceTenantCode,
            sourceTenantCode,
            targetTenantCode,
            targetTenantCode,
            "ISSUED",
            Set.copyOf(permissions),
            CrossTenantPermissionScopes.all(),
            validFrom,
            validUntil,
            description,
            status,
            CrossTenantPermissionScopes.statusReason(status),
            null,
            null
        );
    }
}
