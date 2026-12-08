package com.fms.external;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!external-in-memory")
@DependsOn("externalIntegrationSchemaInitializer")
class JdbcExternalAttachmentRepository implements ExternalAttachmentRepository {
    private final JdbcTemplate jdbcTemplate;

    JdbcExternalAttachmentRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public ExternalAttachmentRecord save(ExternalAttachmentRecord record) {
        jdbcTemplate.update("""
            INSERT INTO external_attachment
              (attachment_id, tenant_code, source_code, original_name, safe_name, content_type,
               file_size, sha256, object_key, status, upload_time, document_version_id)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE status = VALUES(status), document_version_id = VALUES(document_version_id)
            """, record.attachmentId(), record.tenantCode(), record.sourceCode(), record.originalName(),
            record.safeName(), record.contentType(), record.size(), record.sha256(), record.objectKey(),
            record.status().name(), Timestamp.from(record.uploadedAt()), record.documentVersionId());
        return record;
    }

    @Override
    public Optional<ExternalAttachmentRecord> find(String attachmentId) {
        return jdbcTemplate.query("""
            SELECT attachment_id, tenant_code, source_code, original_name, safe_name, content_type,
                   file_size, sha256, object_key, status, upload_time, document_version_id
            FROM external_attachment WHERE attachment_id = ?
            """, (resultSet, rowNumber) -> new ExternalAttachmentRecord(
                resultSet.getString("attachment_id"), resultSet.getString("tenant_code"),
                resultSet.getString("source_code"), resultSet.getString("original_name"),
                resultSet.getString("safe_name"), resultSet.getString("content_type"),
                resultSet.getLong("file_size"), resultSet.getString("sha256"),
                resultSet.getString("object_key"), ExternalAttachmentStatus.valueOf(resultSet.getString("status")),
                resultSet.getTimestamp("upload_time").toInstant(),
                resultSet.getObject("document_version_id", Long.class)
            ), attachmentId).stream().findFirst();
    }

    @Override
    public List<ExternalAttachmentRecord> findByDocumentId(long documentId) {
        return jdbcTemplate.query("""
            SELECT a.attachment_id, a.tenant_code, a.source_code, a.original_name,
                   a.safe_name, a.content_type, a.file_size, a.sha256, a.object_key,
                   a.status, a.upload_time, a.document_version_id
            FROM external_attachment a
            JOIN external_document_version v ON v.id = a.document_version_id
            WHERE v.document_id = ?
            ORDER BY v.source_version, a.upload_time, a.attachment_id
            """, (resultSet, rowNumber) -> new ExternalAttachmentRecord(
                resultSet.getString("attachment_id"), resultSet.getString("tenant_code"),
                resultSet.getString("source_code"), resultSet.getString("original_name"),
                resultSet.getString("safe_name"), resultSet.getString("content_type"),
                resultSet.getLong("file_size"), resultSet.getString("sha256"),
                resultSet.getString("object_key"), ExternalAttachmentStatus.valueOf(resultSet.getString("status")),
                resultSet.getTimestamp("upload_time").toInstant(),
                resultSet.getObject("document_version_id", Long.class)
            ), documentId);
    }

    @Override
    public List<ExternalAttachmentRecord> findUnlinkedBefore(Instant cutoff) {
        return jdbcTemplate.queryForList(
            "SELECT attachment_id FROM external_attachment WHERE document_version_id IS NULL AND upload_time <= ?",
            String.class, Timestamp.from(cutoff)
        ).stream().map(id -> find(id).orElseThrow()).toList();
    }

    @Override
    public boolean claimForCleanup(
        String attachmentId, Instant cutoff, Instant now, Instant leaseUntil
    ) {
        return jdbcTemplate.update("""
            UPDATE external_attachment
            SET cleanup_status = 'CLAIMED',
                cleanup_lease_until = ?,
                cleanup_next_attempt_at = NULL,
                cleanup_last_error = NULL
            WHERE attachment_id = ?
              AND document_version_id IS NULL
              AND upload_time <= ?
              AND (
                cleanup_status = 'PENDING'
                OR (cleanup_status = 'RETRY'
                    AND (cleanup_next_attempt_at IS NULL OR cleanup_next_attempt_at <= ?))
                OR (cleanup_status = 'CLAIMED'
                    AND cleanup_lease_until IS NOT NULL AND cleanup_lease_until <= ?)
              )
            """, Timestamp.from(leaseUntil), attachmentId, Timestamp.from(cutoff),
            Timestamp.from(now), Timestamp.from(now)) == 1;
    }

    @Override
    public void markCleanupFailure(String attachmentId, Instant nextAttemptAt, String safeFailureCode) {
        jdbcTemplate.update("""
            UPDATE external_attachment
            SET cleanup_status = 'RETRY',
                cleanup_attempts = cleanup_attempts + 1,
                cleanup_lease_until = NULL,
                cleanup_next_attempt_at = ?,
                cleanup_last_error = ?
            WHERE attachment_id = ? AND cleanup_status = 'CLAIMED'
            """, Timestamp.from(nextAttemptAt), safeFailureCode, attachmentId);
    }

    @Override
    public boolean deleteIfUnlinked(String attachmentId) {
        return jdbcTemplate.update("""
            DELETE FROM external_attachment
            WHERE attachment_id = ?
              AND document_version_id IS NULL
              AND cleanup_status = 'CLAIMED'
            """, attachmentId) == 1;
    }

    @Override
    public boolean linkIfAvailable(String attachmentId, long documentVersionId) {
        return jdbcTemplate.update("""
            UPDATE external_attachment
            SET status = 'LINKED',
                document_version_id = ?,
                cleanup_lease_until = NULL,
                cleanup_next_attempt_at = NULL,
                cleanup_last_error = NULL
            WHERE attachment_id = ?
              AND document_version_id IS NULL
              AND status = 'AVAILABLE'
              AND cleanup_status = 'PENDING'
            """, documentVersionId, attachmentId) == 1;
    }

    @Override
    public void delete(String attachmentId) {
        jdbcTemplate.update("DELETE FROM external_attachment WHERE attachment_id = ? AND document_version_id IS NULL", attachmentId);
    }
}
