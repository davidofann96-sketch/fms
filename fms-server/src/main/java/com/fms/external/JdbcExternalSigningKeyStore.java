package com.fms.external;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.external.ExternalSigningKeyStore.ExternalSigningClient;
import com.fms.external.ExternalSigningKeyStore.StoredSigningKey;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!external-in-memory")
@DependsOn("externalIntegrationSchemaInitializer")
class JdbcExternalSigningKeyStore implements ExternalSigningKeyStore {
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    JdbcExternalSigningKeyStore(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public void registerClient(ExternalSigningClient client, StoredSigningKey signingKey) {
        jdbcTemplate.update("""
            INSERT INTO external_client
              (id, client_id, tenant_code, system_name, source_code, preparer_name,
               description, scopes_json, status, create_time, update_time)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            client.credentialId(),
            client.clientId(),
            client.tenantCode(),
            client.systemName(),
            client.sourceCode(),
            client.preparerName(),
            client.description(),
            scopesJson(client.scopes()),
            client.status(),
            client.createdAt(),
            client.updatedAt()
        );
        insertKey(signingKey);
    }

    @Override
    public Optional<ExternalSigningClient> findClient(String clientId) {
        return jdbcTemplate.query("""
            SELECT id, client_id, tenant_code, system_name, source_code, preparer_name,
                   description, scopes_json, status, create_time, update_time
            FROM external_client
            WHERE client_id = ?
            """, (resultSet, rowNumber) -> new ExternalSigningClient(
                resultSet.getLong("id"),
                resultSet.getString("client_id"),
                resultSet.getString("tenant_code"),
                resultSet.getString("source_code"),
                resultSet.getString("system_name"),
                resultSet.getString("preparer_name"),
                resultSet.getString("description"),
                parseScopes(resultSet.getString("scopes_json")),
                resultSet.getString("status"),
                resultSet.getTimestamp("create_time").toLocalDateTime(),
                resultSet.getTimestamp("update_time").toLocalDateTime()
            ), clientId).stream().findFirst();
    }

    @Override
    public List<StoredSigningKey> findUsableKeys(String clientId, LocalDateTime now) {
        return jdbcTemplate.query("""
            SELECT id, client_id, key_fingerprint, encrypted_signing_key, status,
                   valid_from, valid_until
            FROM external_client_key
            WHERE client_id = ?
              AND valid_from <= ?
              AND (status = 'ACTIVE' OR (status = 'OVERLAP' AND valid_until > ?))
            ORDER BY CASE status WHEN 'ACTIVE' THEN 0 ELSE 1 END, id DESC
            """, (resultSet, rowNumber) -> mapKey(resultSet), clientId, now, now);
    }

    @Override
    public void rotate(String clientId, StoredSigningKey signingKey, LocalDateTime overlapUntil) {
        jdbcTemplate.update("""
            UPDATE external_client_key
            SET status = 'OVERLAP', valid_until = ?
            WHERE client_id = ? AND status = 'ACTIVE'
            """, overlapUntil, clientId);
        insertKey(signingKey);
    }

    @Override
    public void emergencyRotate(String clientId, StoredSigningKey signingKey, LocalDateTime revokedAt) {
        jdbcTemplate.update("""
            UPDATE external_client_key
            SET status = 'REVOKED', valid_until = ?, revoke_time = ?
            WHERE client_id = ? AND status IN ('ACTIVE', 'OVERLAP')
            """, revokedAt, revokedAt, clientId);
        insertKey(signingKey);
    }

    @Override
    public void setClientStatus(String clientId, String status) {
        int affected = jdbcTemplate.update(
            "UPDATE external_client SET status = ? WHERE client_id = ?",
            status,
            clientId
        );
        if (affected != 1) {
            throw new IllegalArgumentException("External signing client was not found.");
        }
    }

    @Override
    public void updateClientScopes(String clientId, Set<ExternalCredentialScope> scopes) {
        int affected = jdbcTemplate.update(
            "UPDATE external_client SET scopes_json = ? WHERE client_id = ?",
            scopesJson(scopes),
            clientId
        );
        if (affected != 1) {
            throw new IllegalArgumentException("External signing client was not found.");
        }
    }

    @Override
    public void updateClientMetadata(String clientId, String systemName, String preparerName, String description) {
        int affected = jdbcTemplate.update("""
            UPDATE external_client
            SET system_name = ?, preparer_name = ?, description = ?, update_time = CURRENT_TIMESTAMP
            WHERE client_id = ?
            """, systemName, preparerName, description, clientId);
        if (affected != 1) {
            throw new IllegalArgumentException("External signing client was not found.");
        }
    }

    @Override
    public void deleteClient(String clientId) {
        jdbcTemplate.update("DELETE FROM external_client_key WHERE client_id = ?", clientId);
        jdbcTemplate.update("DELETE FROM external_client WHERE client_id = ?", clientId);
    }

    private StoredSigningKey insertKey(StoredSigningKey key) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO external_client_key
                  (client_id, key_fingerprint, encrypted_signing_key, status,
                   valid_from, valid_until)
                VALUES (?, ?, ?, ?, ?, ?)
                """, Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, key.clientId());
            statement.setString(2, key.fingerprint());
            statement.setBytes(3, key.encryptedSigningKey());
            statement.setString(4, key.status());
            statement.setTimestamp(5, Timestamp.valueOf(key.validFrom()));
            if (key.validUntil() == null) {
                statement.setTimestamp(6, null);
            } else {
                statement.setTimestamp(6, Timestamp.valueOf(key.validUntil()));
            }
            return statement;
        }, keyHolder);
        return key;
    }

    private StoredSigningKey mapKey(java.sql.ResultSet resultSet) throws java.sql.SQLException {
        Timestamp validUntil = resultSet.getTimestamp("valid_until");
        return new StoredSigningKey(
            resultSet.getLong("id"),
            resultSet.getString("client_id"),
            resultSet.getString("key_fingerprint"),
            resultSet.getBytes("encrypted_signing_key"),
            resultSet.getString("status"),
            resultSet.getTimestamp("valid_from").toLocalDateTime(),
            validUntil == null ? null : validUntil.toLocalDateTime()
        );
    }

    private String scopesJson(Set<ExternalCredentialScope> scopes) {
        try {
            return objectMapper.writeValueAsString(scopes.stream()
                .map(ExternalCredentialScope::value)
                .sorted()
                .toList());
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("External credential scopes are invalid.", exception);
        }
    }

    private Set<ExternalCredentialScope> parseScopes(String json) {
        try {
            return Arrays.stream(objectMapper.readValue(json, String[].class))
                .map(ExternalCredentialScope::fromValue)
                .collect(Collectors.toUnmodifiableSet());
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            throw new IllegalStateException("Stored external credential scopes are invalid.", exception);
        }
    }
}
