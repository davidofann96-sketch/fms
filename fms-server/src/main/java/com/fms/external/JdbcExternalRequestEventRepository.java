package com.fms.external;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.Optional;
import java.util.List;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!external-in-memory")
@DependsOn("externalIntegrationSchemaInitializer")
class JdbcExternalRequestEventRepository implements ExternalRequestEventRepository {
    private final JdbcTemplate jdbcTemplate;

    JdbcExternalRequestEventRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public ExternalRequestEvent insertAttempt(ExternalRequestAttempt attempt) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO external_request_event
                  (request_id, tenant_code, source_code, source_no, source_version, action,
                   body_sha256, encrypted_body, outcome)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'PROCESSING')
                """, Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, attempt.requestId());
            statement.setString(2, attempt.tenantCode());
            statement.setString(3, attempt.sourceCode());
            statement.setString(4, attempt.sourceNo());
            statement.setInt(5, attempt.sourceVersion());
            statement.setString(6, attempt.action());
            statement.setString(7, attempt.bodySha256());
            statement.setBytes(8, attempt.encryptedBody());
            return statement;
        }, keyHolder);
        Number id = keyHolder.getKey();
        if (id == null) {
            throw new IllegalStateException("External request event id was not generated.");
        }
        return findById(id.longValue()).orElseThrow();
    }

    @Override
    public AttemptClaim claimAttempt(ExternalRequestAttempt attempt) {
        Optional<ExternalRequestEvent> observed = findByRequestId(attempt.requestId());
        if (observed.isPresent()) {
            ExternalRequestEvent locked = findByRequestIdForUpdate(attempt.requestId())
                .orElseThrow(() -> new IllegalStateException("External request event claim failed."));
            return new AttemptClaim(locked, false);
        }
        int inserted = jdbcTemplate.update("""
            INSERT IGNORE INTO external_request_event
              (request_id, tenant_code, source_code, source_no, source_version, action,
               body_sha256, encrypted_body, outcome)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'PROCESSING')
            """,
            attempt.requestId(),
            attempt.tenantCode(),
            attempt.sourceCode(),
            attempt.sourceNo(),
            attempt.sourceVersion(),
            attempt.action(),
            attempt.bodySha256(),
            attempt.encryptedBody()
        );
        ExternalRequestEvent event = findByRequestIdForUpdate(attempt.requestId())
            .orElseThrow(() -> new IllegalStateException("External request event claim failed."));
        return new AttemptClaim(event, inserted == 1);
    }

    @Override
    public Optional<ExternalRequestEvent> findByRequestId(String requestId) {
        return jdbcTemplate.query(
            SELECT_COLUMNS + " WHERE request_id = ?",
            (resultSet, rowNumber) -> map(resultSet),
            requestId
        ).stream().findFirst();
    }

    @Override
    public Optional<ExternalRequestEvent> findByRequestIdForUpdate(String requestId) {
        return jdbcTemplate.query(
            SELECT_COLUMNS + " WHERE request_id = ? FOR UPDATE",
            (resultSet, rowNumber) -> map(resultSet),
            requestId
        ).stream().findFirst();
    }

    @Override
    public void saveResponse(long id, String outcome, String responseJson, String errorCode) {
        int affected = jdbcTemplate.update("""
            UPDATE external_request_event
            SET outcome = ?, response_json = ?, error_code = ?
            WHERE id = ? AND outcome <> 'BUSINESS_REJECTED'
            """, outcome, responseJson, errorCode, id);
        if (affected != 1) {
            throw new IllegalArgumentException("External request event was not found.");
        }
    }

    @Override
    public Optional<ExternalRequestEvent> findById(long id) {
        return jdbcTemplate.query(
            SELECT_COLUMNS + " WHERE id = ?",
            (resultSet, rowNumber) -> map(resultSet),
            id
        ).stream().findFirst();
    }

    @Override
    public List<ExternalRequestEvent> findByDocument(
        String tenantCode,
        String sourceCode,
        String sourceNo
    ) {
        return jdbcTemplate.query(
            SELECT_COLUMNS + " WHERE tenant_code = ? AND source_code = ? AND source_no = ? ORDER BY id",
            (resultSet, rowNumber) -> map(resultSet),
            tenantCode,
            sourceCode,
            sourceNo
        );
    }

    @Override
    public List<ExternalRequestEvent> findChangesAfter(
        String tenantCode,
        String sourceCode,
        long cursor,
        int limit
    ) {
        return jdbcTemplate.query(
            SELECT_COLUMNS + " WHERE tenant_code = ? AND source_code = ? AND id > ? ORDER BY id LIMIT ?",
            (resultSet, rowNumber) -> map(resultSet),
            tenantCode,
            sourceCode,
            cursor,
            limit
        );
    }

    @Override
    public List<ExternalRequestEvent> findRejected(String tenantCode, int limit) {
        return jdbcTemplate.query(
            SELECT_COLUMNS + " WHERE tenant_code = ? AND outcome IN ('BUSINESS_REJECTED', 'TECHNICAL_FAILED', 'FAILED') ORDER BY id DESC LIMIT ?",
            (resultSet, rowNumber) -> map(resultSet),
            tenantCode,
            limit
        );
    }

    private ExternalRequestEvent map(java.sql.ResultSet resultSet) throws java.sql.SQLException {
        return new ExternalRequestEvent(
            resultSet.getLong("id"),
            resultSet.getString("request_id"),
            resultSet.getString("tenant_code"),
            resultSet.getString("source_code"),
            resultSet.getString("source_no"),
            resultSet.getInt("source_version"),
            resultSet.getString("action"),
            resultSet.getString("body_sha256"),
            resultSet.getBytes("encrypted_body"),
            resultSet.getString("outcome"),
            resultSet.getString("response_json"),
            resultSet.getString("error_code"),
            resultSet.getTimestamp("create_time").toLocalDateTime()
        );
    }

    private static final String SELECT_COLUMNS = """
        SELECT id, request_id, tenant_code, source_code, source_no, source_version,
               action, body_sha256, encrypted_body, outcome, response_json,
               error_code, create_time
        FROM external_request_event
        """;
}
