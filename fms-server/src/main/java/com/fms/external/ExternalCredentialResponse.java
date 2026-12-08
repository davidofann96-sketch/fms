package com.fms.external;

import java.time.LocalDateTime;
import java.util.Set;

public record ExternalCredentialResponse(
    long credentialId, String source, String systemName, boolean enabled, boolean allowQuery, LocalDateTime createdAt,
    LocalDateTime lastCallAt, long recentSuccessCount, long recentFailureCount, String preparerName, String description,
    String clientId, Set<String> scopes
) {
    public ExternalCredentialResponse(long credentialId, String source, String systemName, boolean enabled, boolean allowQuery, LocalDateTime createdAt) {
        this(credentialId, source, systemName, enabled, allowQuery, createdAt, null, 0, 0, "", "", "", Set.of());
    }

    public ExternalCredentialResponse(long credentialId, String source, String systemName, boolean enabled, boolean allowQuery,
                                      LocalDateTime createdAt, LocalDateTime lastCallAt, long recentSuccessCount, long recentFailureCount) {
        this(credentialId, source, systemName, enabled, allowQuery, createdAt, lastCallAt, recentSuccessCount, recentFailureCount, "", "", "", Set.of());
    }
}
