package com.fms.external;

import java.util.Set;

/** 外部 API 已鉴权身份，不具备内部用户权限。 */
public record ExternalApiPrincipal(
    long credentialId,
    String tenantCode,
    String source,
    String systemName,
    String preparerName,
    boolean allowQuery,
    String clientId,
    Set<ExternalCredentialScope> scopes
) {
    public ExternalApiPrincipal(long credentialId, String tenantCode, String source, String systemName, String preparerName, boolean allowQuery) {
        this(credentialId, tenantCode, source, systemName, preparerName, allowQuery, "", Set.of());
    }

    public ExternalApiPrincipal(long credentialId, String tenantCode, String source, String systemName, boolean allowQuery) {
        this(credentialId, tenantCode, source, systemName, "", allowQuery);
    }

    boolean hasScope(ExternalCredentialScope scope) {
        return scopes.contains(scope);
    }
}
