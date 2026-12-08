package com.fms.auxiliary;

import jakarta.validation.constraints.NotBlank;

public record AuxiliaryInitializeRequest(@NotBlank String tenantCode) {
}
