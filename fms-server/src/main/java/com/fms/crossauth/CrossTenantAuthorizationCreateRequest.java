package com.fms.crossauth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.util.Set;

public record CrossTenantAuthorizationCreateRequest(
    @NotBlank String targetTenantCode,
    @NotEmpty Set<CrossTenantPermission> permissions,
    @NotNull LocalDate validFrom,
    @NotNull LocalDate validUntil,
    String description
) {
}
