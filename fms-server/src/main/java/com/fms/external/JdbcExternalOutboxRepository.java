package com.fms.external;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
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
class JdbcExternalOutboxRepository implements ExternalOutboxRepository {
    private final JdbcTemplate jdbcTemplate;

    JdbcExternalOutboxRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public ExternalOutboxEvent enqueue(
        String tenantCode,
        String eventKey,
        String eventType,
        String payloadJson
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO external_outbox
                  (tenant_code, event_key, event_type, payload_json, status)
                VALUES (?, ?, ?, ?, 'PENDING')
                """, Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, tenantCode);
            statement.setString(2, eventKey);
            statement.setString(3, eventType);
            statement.setString(4, payloadJson);
            return statement;
        }, keyHolder);
        Number id = keyHolder.getKey();
        if (id == null) {
            throw new IllegalStateException("External outbox event id was not generated.");
        }
        return findById(id.longValue()).orElseThrow();
    }

    @Override
    public Optional<ExternalOutboxEvent> findByEventKey(String eventKey) {
        return jdbcTemplate.query(
            SELECT_COLUMNS + " WHERE event_key = ?",
            (resultSet, rowNumber) -> map(resultSet),
            eventKey
        ).stream().findFirst();
    }

    @Override
    public List<ExternalOutboxEvent> findDispatchable(String tenantCode, int limit, LocalDateTime now) {
        return jdbcTemplate.query("""
            SELECT id, tenant_code, event_key, event_type, payload_json, status,
                   attempts, next_attempt_at, create_time, delivered_at
            FROM external_outbox
            WHERE event_type <> 'TEST_VOUCHER'
              AND (? IS NULL OR tenant_code = ?)
              AND ((status = 'PENDING' AND (next_attempt_at IS NULL OR next_attempt_at <= ?))
                OR (status = 'PROCESSING' AND next_attempt_at <= ?))
            ORDER BY id
            LIMIT ?
            """, (resultSet, rowNumber) -> map(resultSet), tenantCode, tenantCode, now, now, limit);
    }

    @Override
    public boolean claim(long id, LocalDateTime claimUntil) {
        return jdbcTemplate.update("""
            UPDATE external_outbox
            SET status = 'PROCESSING', next_attempt_at = ?
            WHERE id = ?
              AND ((status = 'PENDING' AND (next_attempt_at IS NULL OR next_attempt_at <= NOW()))
                OR (status = 'PROCESSING' AND next_attempt_at <= NOW()))
            """, claimUntil, id) == 1;
    }

    @Override
    public void markDelivered(long id, LocalDateTime deliveredAt) {
        int affected = jdbcTemplate.update("""
            UPDATE external_outbox
            SET status = 'DELIVERED', delivered_at = ?, next_attempt_at = NULL
            WHERE id = ? AND status = 'PROCESSING'
            """, deliveredAt, id);
        if (affected != 1) throw new IllegalStateException("External outbox event is not claimed.");
    }

    @Override
    public void markFailed(long id, LocalDateTime nextAttemptAt, boolean dead) {
        int affected = jdbcTemplate.update("""
            UPDATE external_outbox
            SET status = ?, attempts = attempts + 1, next_attempt_at = ?
            WHERE id = ? AND status = 'PROCESSING'
            """, dead ? "DEAD" : "PENDING", dead ? null : nextAttemptAt, id);
        if (affected != 1) throw new IllegalStateException("External outbox event is not claimed.");
    }

    private Optional<ExternalOutboxEvent> findById(long id) {
        return jdbcTemplate.query(
            SELECT_COLUMNS + " WHERE id = ?",
            (resultSet, rowNumber) -> map(resultSet),
            id
        ).stream().findFirst();
    }

    private ExternalOutboxEvent map(java.sql.ResultSet resultSet) throws java.sql.SQLException {
        Timestamp nextAttempt = resultSet.getTimestamp("next_attempt_at");
        Timestamp deliveredAt = resultSet.getTimestamp("delivered_at");
        return new ExternalOutboxEvent(
            resultSet.getLong("id"),
            resultSet.getString("tenant_code"),
            resultSet.getString("event_key"),
            resultSet.getString("event_type"),
            resultSet.getString("payload_json"),
            resultSet.getString("status"),
            resultSet.getInt("attempts"),
            nextAttempt == null ? null : nextAttempt.toLocalDateTime(),
            resultSet.getTimestamp("create_time").toLocalDateTime(),
            deliveredAt == null ? null : deliveredAt.toLocalDateTime()
        );
    }

    private static final String SELECT_COLUMNS = """
        SELECT id, tenant_code, event_key, event_type, payload_json, status,
               attempts, next_attempt_at, create_time, delivered_at
        FROM external_outbox
        """;
}
