package com.fms.crossauth;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.Set;

public record CrossTenantUserAssignmentRequest(
    long userId,
    @NotNull @NotEmpty Set<CrossTenantPermission> permissions
) {
}
