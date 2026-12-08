package com.fms.period;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record CarryForwardRuleCreateRequest(
    @NotBlank String tenantCode,
    @NotBlank String ruleName,
    @NotBlank String sourceScope,
    @NotBlank String targetSubjectCode,
    @NotBlank String direction,
    @NotBlank String frequency,
    @NotNull Boolean enabled
) {
}
