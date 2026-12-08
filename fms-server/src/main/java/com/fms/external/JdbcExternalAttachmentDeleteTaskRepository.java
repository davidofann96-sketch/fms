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
class JdbcExternalAttachmentDeleteTaskRepository implements ExternalAttachmentDeleteTaskRepository {
    private final JdbcTemplate jdbcTemplate;

    JdbcExternalAttachmentDeleteTaskRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void enqueue(ExternalAttachmentDeleteTaskRecord task) {
        jdbcTemplate.update("""
            INSERT INTO external_attachment_delete_task
              (task_type, tenant_code, tenant_id, fence_key, attachment_id, source_code, object_key,
               file_size, sha256, object_version, object_metadata_digest, operation_id, operation_type,
               authorization_id, authorization_item_id, status, attempts, next_attempt_at, lease_until,
               claim_token, last_error, created_at, completed_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', 0, NULL, NULL, NULL, NULL,
                    CURRENT_TIMESTAMP(6), NULL)
            ON DUPLICATE KEY UPDATE attachment_id = VALUES(attachment_id)
            """, task.orphanCleanupTask() ? "ORPHAN_CLEANUP" : task.taskType(), task.tenantCode(),
            task.tenantId(), task.fenceKey(), task.attachmentId(), task.sourceCode(), task.objectKey(),
            task.fileSize(), task.sha256(), task.objectVersion(), task.objectMetadataDigest(),
            task.operationId(), task.operationType(), task.authorizationId(), task.authorizationItemId());
    }

    @Override
    public List<ExternalAttachmentDeleteTaskRecord> findDue(String tenantCode, Instant now, int limit) {
        String tenantClause = tenantCode == null ? "" : " AND tenant_code = ?";
        String sql = """
            SELECT id, task_type, tenant_code, tenant_id, fence_key, attachment_id, source_code, object_key,
                   file_size, sha256, object_version, object_metadata_digest, operation_id, operation_type,
                   authorization_id, authorization_item_id, status, attempts, next_attempt_at, lease_until,
                   claim_token, last_error, created_at, completed_at
            FROM external_attachment_delete_task
            WHERE (status = 'PENDING'
               OR (status = 'RETRY' AND (next_attempt_at IS NULL OR next_attempt_at <= ?))
               OR ((status = 'CLAIMED' OR status = 'PROCESSING')
                   AND lease_until IS NOT NULL AND lease_until <= ?))
            """ + tenantClause + " ORDER BY id LIMIT ?";
        if (tenantCode == null) {
            return jdbcTemplate.query(sql, this::map, Timestamp.from(now), Timestamp.from(now), limit);
        }
        return jdbcTemplate.query(sql, this::map, Timestamp.from(now), Timestamp.from(now), tenantCode, limit);
    }

    @Override
    public Optional<ExternalAttachmentDeleteTaskRecord> findForUpdate(long taskId) {
        return jdbcTemplate.query("""
            SELECT id, task_type, tenant_code, tenant_id, fence_key, attachment_id, source_code, object_key,
                   file_size, sha256, object_version, object_metadata_digest, operation_id, operation_type,
                   authorization_id, authorization_item_id, status, attempts, next_attempt_at, lease_until,
                   claim_token, last_error, created_at, completed_at
            FROM external_attachment_delete_task WHERE id = ? FOR UPDATE
            """, this::map, taskId).stream().findFirst();
    }

    @Override
    public boolean claim(long taskId, String claimToken, Instant now, Instant leaseUntil) {
        if (claimToken == null || claimToken.isBlank()) return false;
        return jdbcTemplate.update("""
            UPDATE external_attachment_delete_task
            SET status = 'CLAIMED',
                attempts = attempts + 1,
                lease_until = ?,
                claim_token = ?,
                next_attempt_at = NULL,
                last_error = NULL
            WHERE id = ?
              AND (claim_token IS NULL OR claim_token <> ?)
              AND (
                status = 'PENDING'
                OR (status = 'RETRY' AND (next_attempt_at IS NULL OR next_attempt_at <= ?))
                OR ((status = 'CLAIMED' OR status = 'PROCESSING')
                    AND lease_until IS NOT NULL AND lease_until <= ?)
              )
            """, Timestamp.from(leaseUntil), claimToken, taskId, claimToken,
            Timestamp.from(now), Timestamp.from(now)) == 1;
    }

    @Override
    public boolean markDone(long taskId, String claimToken, Instant completedAt) {
        return jdbcTemplate.update("""
            UPDATE external_attachment_delete_task
            SET status = 'DONE', lease_until = NULL, claim_token = NULL, next_attempt_at = NULL,
                last_error = NULL, completed_at = ?
            WHERE id = ? AND (status = 'CLAIMED' OR status = 'PROCESSING') AND claim_token = ?
            """, Timestamp.from(completedAt), taskId, claimToken) == 1;
    }

    @Override
    public boolean markRetry(long taskId, String claimToken, Instant nextAttemptAt, String safeErrorCode) {
        return jdbcTemplate.update("""
            UPDATE external_attachment_delete_task
            SET status = 'RETRY', lease_until = NULL, claim_token = NULL,
                next_attempt_at = ?, last_error = ?
            WHERE id = ? AND (status = 'CLAIMED' OR status = 'PROCESSING') AND claim_token = ?
            """, Timestamp.from(nextAttemptAt), safeErrorCode, taskId, claimToken) == 1;
    }

    @Override
    public boolean markBlocked(long taskId, String claimToken, String safeErrorCode) {
        return jdbcTemplate.update("""
            UPDATE external_attachment_delete_task
            SET status = 'BLOCKED', lease_until = NULL, claim_token = NULL,
                next_attempt_at = NULL, last_error = ?
            WHERE id = ? AND (status = 'CLAIMED' OR status = 'PROCESSING') AND claim_token = ?
            """, safeErrorCode, taskId, claimToken) == 1;
    }

    @Override
    public boolean markBlockedWithoutClaim(long taskId, String safeErrorCode) {
        return jdbcTemplate.update("""
            UPDATE external_attachment_delete_task
            SET status = 'BLOCKED', lease_until = NULL, claim_token = NULL,
                next_attempt_at = NULL, last_error = ?
            WHERE id = ?
              AND (
                status = 'PENDING'
                OR (status = 'RETRY' AND (next_attempt_at IS NULL OR next_attempt_at <= CURRENT_TIMESTAMP(6)))
                OR ((status = 'CLAIMED' OR status = 'PROCESSING')
                    AND lease_until IS NOT NULL AND lease_until <= CURRENT_TIMESTAMP(6))
              )
            """, safeErrorCode, taskId) == 1;
    }

    @Override
    public Optional<ExternalAttachmentDeleteTaskRecord> find(long taskId) {
        return jdbcTemplate.query("""
            SELECT id, task_type, tenant_code, tenant_id, fence_key, attachment_id, source_code, object_key,
                   file_size, sha256, object_version, object_metadata_digest, operation_id, operation_type,
                   authorization_id, authorization_item_id, status, attempts, next_attempt_at, lease_until,
                   claim_token, last_error, created_at, completed_at
            FROM external_attachment_delete_task WHERE id = ?
            """, this::map, taskId).stream().findFirst();
    }

    private ExternalAttachmentDeleteTaskRecord map(
        java.sql.ResultSet resultSet, int rowNumber
    ) throws java.sql.SQLException {
        return new ExternalAttachmentDeleteTaskRecord(
            resultSet.getLong("id"),
            resultSet.getString("task_type"),
            resultSet.getString("tenant_code"),
            resultSet.getLong("tenant_id"),
            resultSet.getString("fence_key"),
            resultSet.getString("attachment_id"),
            resultSet.getString("source_code"),
            resultSet.getString("object_key"),
            resultSet.getLong("file_size"),
            resultSet.getString("sha256"),
            resultSet.getString("object_version"),
            resultSet.getString("object_metadata_digest"),
            resultSet.getString("operation_id"),
            resultSet.getString("operation_type"),
            nullableLong(resultSet, "authorization_id"),
            nullableLong(resultSet, "authorization_item_id"),
            resultSet.getString("status"),
            resultSet.getInt("attempts"),
            instant(resultSet, "next_attempt_at"),
            instant(resultSet, "lease_until"),
            resultSet.getString("claim_token"),
            resultSet.getString("last_error"),
            instant(resultSet, "created_at"),
            instant(resultSet, "completed_at")
        );
    }

    private Instant instant(java.sql.ResultSet resultSet, String column) throws java.sql.SQLException {
        Timestamp value = resultSet.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private Long nullableLong(java.sql.ResultSet resultSet, String column) throws java.sql.SQLException {
        long value = resultSet.getLong(column);
        return resultSet.wasNull() ? null : value;
    }
}
