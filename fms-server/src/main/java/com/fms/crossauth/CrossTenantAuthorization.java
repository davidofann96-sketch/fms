package com.fms.crossauth;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Set;

record CrossTenantAuthorization(
    long id,
    String sourceTenantCode,
    String targetTenantCode,
    Set<CrossTenantPermission> permissions,
    LocalDate validFrom,
    LocalDate validUntil,
    String description,
    CrossTenantAuthorizationStatus status,
    LocalDateTime createTime,
    LocalDateTime updateTime
) {
    boolean isEffectiveOn(LocalDate date) {
        return status == CrossTenantAuthorizationStatus.ACTIVE
            && !date.isBefore(validFrom)
            && !date.isAfter(validUntil);
    }

    CrossTenantAuthorization withStatus(CrossTenantAuthorizationStatus newStatus, LocalDateTime time) {
        return new CrossTenantAuthorization(
            id, sourceTenantCode, targetTenantCode, permissions, validFrom, validUntil, description,
            newStatus, createTime, time
        );
    }

    CrossTenantAuthorization withUpdatedValues(
        Set<CrossTenantPermission> newPermissions, LocalDate newValidUntil, String newDescription, LocalDateTime time
    ) {
        return new CrossTenantAuthorization(
            id, sourceTenantCode, targetTenantCode, Set.copyOf(newPermissions), validFrom, newValidUntil,
            newDescription == null ? "" : newDescription, status, createTime, time
        );
    }
}
