package com.fms.external;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

interface ExternalSigningKeyStore {
    void registerClient(ExternalSigningClient client, StoredSigningKey signingKey);

    Optional<ExternalSigningClient> findClient(String clientId);

    List<StoredSigningKey> findUsableKeys(String clientId, LocalDateTime now);

    void rotate(String clientId, StoredSigningKey signingKey, LocalDateTime overlapUntil);

    void emergencyRotate(String clientId, StoredSigningKey signingKey, LocalDateTime revokedAt);

    void setClientStatus(String clientId, String status);

    void updateClientScopes(String clientId, Set<ExternalCredentialScope> scopes);

    void updateClientMetadata(
        String clientId,
        String systemName,
        String preparerName,
        String description
    );

    void deleteClient(String clientId);

    record ExternalSigningClient(
        long credentialId,
        String clientId,
        String tenantCode,
        String sourceCode,
        String systemName,
        String preparerName,
        String description,
        Set<ExternalCredentialScope> scopes,
        String status,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
    ) {
        public ExternalSigningClient {
            scopes = Set.copyOf(scopes);
        }
    }

    record StoredSigningKey(
        long id,
        String clientId,
        String fingerprint,
        byte[] encryptedSigningKey,
        String status,
        LocalDateTime validFrom,
        LocalDateTime validUntil
    ) {
        public StoredSigningKey {
            encryptedSigningKey = encryptedSigningKey.clone();
        }

        @Override
        public byte[] encryptedSigningKey() {
            return encryptedSigningKey.clone();
        }
    }
}
