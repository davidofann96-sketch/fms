package com.fms.auxiliary;

import jakarta.validation.constraints.NotBlank;

public record AuxiliaryRuleApplyTemplateRequest(
    @NotBlank String tenantCode,
    @NotBlank String versionCode,
    @NotBlank String templateCode,
    @NotBlank String subjectScope
) {
}
