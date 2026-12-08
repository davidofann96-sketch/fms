package com.fms.external;

import java.util.Set;

public record ExternalCredentialCreatedResponse(
    long credentialId,
    String clientId,
    String source,
    String systemName,
    String signingKey,
    Set<String> scopes,
    boolean allowQuery
) {
}
