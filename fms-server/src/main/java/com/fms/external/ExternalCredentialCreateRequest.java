package com.fms.external;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

public record ExternalCredentialCreateRequest(
    @NotBlank @Size(max = 32) String source,
    @NotBlank @Size(max = 64) String systemName,
    boolean allowQuery,
    @Size(max = 64) String preparerName,
    @Size(max = 512) String description,
    List<String> scopes
) {
    public ExternalCredentialCreateRequest(String source, String systemName, boolean allowQuery) {
        this(source, systemName, allowQuery, "", "", List.of());
    }
}
