package com.fms.crossauth;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.util.Set;

/** 授权方可编辑的字段；不允许变更被授权企业或有效期开始日。 */
public record CrossTenantAuthorizationUpdateRequest(
    @NotEmpty Set<CrossTenantPermission> permissions,
    @NotNull LocalDate validUntil,
    String description
) {
}
