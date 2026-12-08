package com.fms.auxiliary;

import jakarta.validation.constraints.NotBlank;

public record AuxiliaryRuleStatusRequest(
    @NotBlank String tenantCode,
    boolean enabled,
    boolean confirmedImpact
) {
}
