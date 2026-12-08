package com.fms.external;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!external-in-memory")
@DependsOn("externalIntegrationSchemaInitializer")
class JdbcExternalAttachmentDeleteAuthorizationRepository
    implements ExternalAttachmentDeleteAuthorizationRepository {
    private final JdbcTemplate jdbcTemplate;

    JdbcExternalAttachmentDeleteAuthorizationRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public ExternalAttachmentDeleteAuthorizationRecord saveEnvelope(
        ExternalAttachmentDeleteAuthorizationRecord envelope
    ) {
        if (envelope == null || envelope.operationId() == null || envelope.operationId().isBlank()) {
            throw new IllegalArgumentException("授权信封操作标识不能为空");
        }
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO external_attachment_delete_authorization
                  (operation_id, operation_type, tenant_id, tenant_code, fence_key,
                   archive_sha256, archive_state_digest, attachment_manifest_sha256,
                   envelope_sha256, attachment_count, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, envelope.operationId());
            statement.setString(2, envelope.operationType());
            statement.setLong(3, envelope.tenantId());
            statement.setString(4, envelope.tenantCode());
            statement.setString(5, envelope.fenceKey());
            statement.setString(6, envelope.archiveSha256());
            statement.setString(7, envelope.archiveStateDigest());
            statement.setString(8, envelope.attachmentManifestSha256());
            statement.setString(9, envelope.envelopeSha256());
            statement.setInt(10, envelope.attachmentCount());
            if (envelope.createdAt() == null) {
                statement.setTimestamp(11, null);
            } else {
                statement.setTimestamp(11, Timestamp.from(envelope.createdAt()));
            }
            return statement;
        }, keyHolder);
        long id = keyHolder.getKey() == null ? 0L : keyHolder.getKey().longValue();
        if (id <= 0) {
            id = findByOperationId(envelope.operationId()).map(ExternalAttachmentDeleteAuthorizationRecord::id)
                .orElseThrow(() -> new IllegalStateException("授权信封写入后无法读取"));
        }
        return findById(id).orElseThrow(() -> new IllegalStateException("授权信封写入后无法读取"));
    }

    @Override
    public ExternalAttachmentDeleteAuthorizationItemRecord saveItem(
        ExternalAttachmentDeleteAuthorizationItemRecord item
    ) {
        if (item == null || item.authorizationId() <= 0) throw new IllegalArgumentException("授权项信封不能为空");
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO external_attachment_delete_authorization_item
                  (authorization_id, tenant_id, tenant_code, source_code, attachment_id,
                   object_key, file_size, sha256, object_version, object_metadata_digest, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, item.authorizationId());
            statement.setLong(2, item.tenantId());
            statement.setString(3, item.tenantCode());
            statement.setString(4, item.sourceCode());
            statement.setString(5, item.attachmentId());
            statement.setString(6, item.objectKey());
            statement.setLong(7, item.fileSize());
            statement.setString(8, item.sha256());
            statement.setString(9, item.objectVersion());
            statement.setString(10, item.objectMetadataDigest());
            if (item.createdAt() == null) {
                statement.setTimestamp(11, null);
            } else {
                statement.setTimestamp(11, Timestamp.from(item.createdAt()));
            }
            return statement;
        }, keyHolder);
        long id = keyHolder.getKey() == null ? 0L : keyHolder.getKey().longValue();
        if (id <= 0) {
            id = findItems(item.authorizationId()).stream()
                .filter(existing -> existing.attachmentId().equals(item.attachmentId()))
                .map(ExternalAttachmentDeleteAuthorizationItemRecord::id).findFirst()
                .orElseThrow(() -> new IllegalStateException("授权项写入后无法读取"));
        }
        long resolvedId = id;
        return findItems(item.authorizationId()).stream()
            .filter(existing -> existing.id() == resolvedId)
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("授权项写入后无法读取"));
    }

    @Override
    public Optional<ExternalAttachmentDeleteAuthorizationRecord> findById(long id) {
        return jdbcTemplate.query("""
            SELECT id, operation_id, operation_type, tenant_id, tenant_code, fence_key,
                   archive_sha256, archive_state_digest, attachment_manifest_sha256,
                   envelope_sha256, attachment_count, created_at
            FROM external_attachment_delete_authorization WHERE id = ?
            """, this::mapEnvelope, id).stream().findFirst();
    }

    @Override
    public Optional<ExternalAttachmentDeleteAuthorizationRecord> findByOperationId(String operationId) {
        return jdbcTemplate.query("""
            SELECT id, operation_id, operation_type, tenant_id, tenant_code, fence_key,
                   archive_sha256, archive_state_digest, attachment_manifest_sha256,
                   envelope_sha256, attachment_count, created_at
            FROM external_attachment_delete_authorization WHERE operation_id = ?
            """, this::mapEnvelope, operationId).stream().findFirst();
    }

    @Override
    public Optional<ExternalAttachmentDeleteAuthorizationRecord> findLatestByTenant(String tenantCode) {
        return jdbcTemplate.query("""
            SELECT id, operation_id, operation_type, tenant_id, tenant_code, fence_key,
                   archive_sha256, archive_state_digest, attachment_manifest_sha256,
                   envelope_sha256, attachment_count, created_at
            FROM external_attachment_delete_authorization
            WHERE tenant_code = ? ORDER BY id DESC LIMIT 1
            """, this::mapEnvelope, tenantCode).stream().findFirst();
    }

    @Override
    public List<ExternalAttachmentDeleteAuthorizationItemRecord> findItems(long authorizationId) {
        return jdbcTemplate.query("""
            SELECT id, authorization_id, tenant_id, tenant_code, source_code, attachment_id,
                   object_key, file_size, sha256, object_version, object_metadata_digest, created_at
            FROM external_attachment_delete_authorization_item
            WHERE authorization_id = ? ORDER BY id
            """, this::mapItem, authorizationId);
    }

    private ExternalAttachmentDeleteAuthorizationRecord mapEnvelope(
        java.sql.ResultSet resultSet, int rowNumber
    ) throws java.sql.SQLException {
        return new ExternalAttachmentDeleteAuthorizationRecord(
            resultSet.getLong("id"), resultSet.getString("operation_id"), resultSet.getString("operation_type"),
            resultSet.getLong("tenant_id"), resultSet.getString("tenant_code"), resultSet.getString("fence_key"),
            resultSet.getString("archive_sha256"), resultSet.getString("archive_state_digest"),
            resultSet.getString("attachment_manifest_sha256"), resultSet.getString("envelope_sha256"),
            resultSet.getInt("attachment_count"), instant(resultSet, "created_at")
        );
    }

    private ExternalAttachmentDeleteAuthorizationItemRecord mapItem(
        java.sql.ResultSet resultSet, int rowNumber
    ) throws java.sql.SQLException {
        return new ExternalAttachmentDeleteAuthorizationItemRecord(
            resultSet.getLong("id"), resultSet.getLong("authorization_id"), resultSet.getLong("tenant_id"),
            resultSet.getString("tenant_code"), resultSet.getString("source_code"),
            resultSet.getString("attachment_id"), resultSet.getString("object_key"),
            resultSet.getLong("file_size"), resultSet.getString("sha256"),
            resultSet.getString("object_version"), resultSet.getString("object_metadata_digest"),
            instant(resultSet, "created_at")
        );
    }

    private Instant instant(java.sql.ResultSet resultSet, String column) throws java.sql.SQLException {
        Timestamp value = resultSet.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
