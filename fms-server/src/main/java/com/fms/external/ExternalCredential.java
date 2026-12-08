package com.fms.external;

import java.time.LocalDateTime;
import java.util.Set;

record ExternalCredential(
    long credentialId,
    String tenantCode,
    String source,
    String systemName,
    String tokenHash,
    boolean enabled,
    boolean allowQuery,
    LocalDateTime createdAt,
    LocalDateTime updatedAt,
    String preparerName,
    String description,
    String clientId,
    Set<ExternalCredentialScope> scopes
) {
    ExternalCredential {
        systemName = systemName == null ? "" : systemName.trim();
        preparerName = preparerName == null ? "" : preparerName.trim();
        description = description == null ? "" : description.trim();
        clientId = clientId == null || clientId.isBlank() ? "legacy-" + credentialId : clientId.trim();
        scopes = scopes == null || scopes.isEmpty()
            ? defaultScopes(allowQuery)
            : Set.copyOf(scopes);
    }

    ExternalCredential(
        long credentialId, String tenantCode, String source, String systemName, String tokenHash,
        boolean enabled, boolean allowQuery, LocalDateTime createdAt, LocalDateTime updatedAt,
        String preparerName, String description
    ) {
        this(
            credentialId, tenantCode, source, systemName, tokenHash, enabled, allowQuery,
            createdAt, updatedAt, preparerName, description, "legacy-" + credentialId,
            defaultScopes(allowQuery)
        );
    }

    ExternalCredential(
        long credentialId, String tenantCode, String source, String systemName, String tokenHash,
        boolean enabled, boolean allowQuery, LocalDateTime createdAt, LocalDateTime updatedAt
    ) {
        this(credentialId, tenantCode, source, systemName, tokenHash, enabled, allowQuery, createdAt, updatedAt, "", "");
    }

    ExternalCredential withEnabled(boolean newEnabled, LocalDateTime now) {
        return new ExternalCredential(credentialId, tenantCode, source, systemName, tokenHash, newEnabled, allowQuery, createdAt, now, preparerName, description, clientId, scopes);
    }

    ExternalCredential withTokenHash(String newTokenHash, LocalDateTime now) {
        return new ExternalCredential(credentialId, tenantCode, source, systemName, newTokenHash, enabled, allowQuery, createdAt, now, preparerName, description, clientId, scopes);
    }

    ExternalCredential withClientId(String newClientId, String newTokenHash, LocalDateTime now) {
        return new ExternalCredential(credentialId, tenantCode, source, systemName, newTokenHash, enabled, allowQuery,
            createdAt, now, preparerName, description, newClientId, scopes);
    }

    ExternalCredential withAllowQuery(boolean newAllowQuery, LocalDateTime now) {
        return new ExternalCredential(credentialId, tenantCode, source, systemName, tokenHash, enabled, newAllowQuery, createdAt, now, preparerName, description, clientId, defaultScopes(newAllowQuery));
    }

    ExternalCredential withMetadata(String newSystemName, String newPreparerName, String newDescription, LocalDateTime now) {
        return new ExternalCredential(credentialId, tenantCode, source, newSystemName, tokenHash, enabled, allowQuery, createdAt, now,
            newPreparerName, newDescription, clientId, scopes);
    }

    private static Set<ExternalCredentialScope> defaultScopes(boolean allowQuery) {
        if (allowQuery) {
            return Set.of(
                ExternalCredentialScope.DOCUMENT_WRITE,
                ExternalCredentialScope.DOCUMENT_STATUS_READ,
                ExternalCredentialScope.REPORT_BALANCE_SHEET_READ,
                ExternalCredentialScope.REPORT_PROFIT_READ,
                ExternalCredentialScope.REPORT_CASH_FLOW_READ,
                ExternalCredentialScope.REPORT_LEDGER_READ,
                ExternalCredentialScope.REPORT_SUBJECT_BALANCE_READ
            );
        }
        return Set.of(
            ExternalCredentialScope.DOCUMENT_WRITE,
            ExternalCredentialScope.DOCUMENT_STATUS_READ
        );
    }
}
