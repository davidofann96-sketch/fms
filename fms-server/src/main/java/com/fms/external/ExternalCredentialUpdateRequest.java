package com.fms.external;

import jakarta.validation.constraints.NotBlank;

public record ExternalCredentialUpdateRequest(
    @NotBlank String systemName,
    String preparerName,
    String description
) {
}
