package com.fms.external;

import com.fms.external.ExternalSigningKeyStore.ExternalSigningClient;
import com.fms.external.ExternalSigningKeyStore.StoredSigningKey;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("external-in-memory")
class InMemoryExternalSigningKeyStore implements ExternalSigningKeyStore {
    private final ConcurrentHashMap<String, ExternalSigningClient> clients = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<StoredSigningKey>> keys = new ConcurrentHashMap<>();

    @Override
    public synchronized void registerClient(ExternalSigningClient client, StoredSigningKey signingKey) {
        if (clients.putIfAbsent(client.clientId(), client) != null) {
            throw new IllegalStateException("External signing client already exists.");
        }
        keys.put(client.clientId(), new ArrayList<>(List.of(signingKey)));
    }

    @Override
    public Optional<ExternalSigningClient> findClient(String clientId) {
        return Optional.ofNullable(clients.get(clientId));
    }

    @Override
    public synchronized List<StoredSigningKey> findUsableKeys(String clientId, LocalDateTime now) {
        return keys.getOrDefault(clientId, List.of()).stream()
            .filter(key -> !key.validFrom().isAfter(now))
            .filter(key -> key.status().equals("ACTIVE") ||
                (key.status().equals("OVERLAP") && key.validUntil() != null && key.validUntil().isAfter(now)))
            .toList();
    }

    @Override
    public synchronized void rotate(String clientId, StoredSigningKey signingKey, LocalDateTime overlapUntil) {
        List<StoredSigningKey> current = new ArrayList<>();
        for (StoredSigningKey key : keys.getOrDefault(clientId, List.of())) {
            current.add(key.status().equals("ACTIVE")
                ? new StoredSigningKey(
                    key.id(), key.clientId(), key.fingerprint(), key.encryptedSigningKey(),
                    "OVERLAP", key.validFrom(), overlapUntil
                )
                : key);
        }
        current.add(signingKey);
        keys.put(clientId, current);
    }

    @Override
    public synchronized void emergencyRotate(String clientId, StoredSigningKey signingKey, LocalDateTime revokedAt) {
        List<StoredSigningKey> revoked = keys.getOrDefault(clientId, List.of()).stream()
            .map(key -> new StoredSigningKey(
                key.id(), key.clientId(), key.fingerprint(), key.encryptedSigningKey(),
                "REVOKED", key.validFrom(), revokedAt
            ))
            .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        revoked.add(signingKey);
        keys.put(clientId, revoked);
    }

    @Override
    public void setClientStatus(String clientId, String status) {
        clients.compute(clientId, (ignored, client) -> {
            if (client == null) {
                throw new IllegalArgumentException("External signing client was not found.");
            }
            return new ExternalSigningClient(
                client.credentialId(), client.clientId(), client.tenantCode(), client.sourceCode(),
                client.systemName(), client.preparerName(), client.description(), client.scopes(),
                status, client.createdAt(), LocalDateTime.now()
            );
        });
    }

    @Override
    public void updateClientScopes(String clientId, java.util.Set<ExternalCredentialScope> scopes) {
        clients.compute(clientId, (ignored, client) -> {
            if (client == null) {
                throw new IllegalArgumentException("External signing client was not found.");
            }
            return new ExternalSigningClient(
                client.credentialId(), client.clientId(), client.tenantCode(), client.sourceCode(),
                client.systemName(), client.preparerName(), client.description(), scopes,
                client.status(), client.createdAt(), LocalDateTime.now()
            );
        });
    }

    @Override
    public void updateClientMetadata(String clientId, String systemName, String preparerName, String description) {
        clients.compute(clientId, (ignored, client) -> {
            if (client == null) {
                throw new IllegalArgumentException("External signing client was not found.");
            }
            return new ExternalSigningClient(
                client.credentialId(), client.clientId(), client.tenantCode(), client.sourceCode(),
                systemName, preparerName, description, client.scopes(), client.status(),
                client.createdAt(), LocalDateTime.now()
            );
        });
    }

    @Override
    public void deleteClient(String clientId) {
        clients.remove(clientId);
        keys.remove(clientId);
    }
}
