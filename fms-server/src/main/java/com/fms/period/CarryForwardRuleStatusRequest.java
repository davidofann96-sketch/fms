package com.fms.period;

import jakarta.validation.constraints.NotBlank;

public record CarryForwardRuleStatusRequest(
    @NotBlank String tenantCode,
    boolean enabled
) {
}
