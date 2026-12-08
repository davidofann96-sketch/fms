package com.fms.external;

import java.sql.PreparedStatement;
import java.sql.Statement;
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
class JdbcExternalDocumentAggregateRepository implements ExternalDocumentAggregateRepository {
    private final JdbcTemplate jdbcTemplate;

    JdbcExternalDocumentAggregateRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public ExternalDocumentAggregate create(
        String tenantCode,
        String sourceCode,
        String sourceNo,
        int sourceVersion,
        String status
    ) {
        return create(tenantCode, sourceCode, sourceNo, sourceVersion, status, null);
    }

    @Override
    public ExternalDocumentAggregate create(
        String tenantCode,
        String sourceCode,
        String sourceNo,
        int sourceVersion,
        String status,
        Long currentVoucherId
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO external_document
                  (tenant_code, source_code, source_no, current_version, document_status,
                   current_voucher_id, management_mode)
                VALUES (?, ?, ?, ?, ?, ?, 'EXTERNAL_MANAGED')
                """, Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, tenantCode);
            statement.setString(2, sourceCode);
            statement.setString(3, sourceNo);
            statement.setInt(4, sourceVersion);
            statement.setString(5, status);
            if (currentVoucherId == null) {
                statement.setNull(6, java.sql.Types.BIGINT);
            } else {
                statement.setLong(6, currentVoucherId);
            }
            return statement;
        }, keyHolder);
        Number id = keyHolder.getKey();
        if (id == null) {
            throw new IllegalStateException("External document id was not generated.");
        }
        return findById(id.longValue()).orElseThrow();
    }

    @Override
    public InitialClaim claimInitial(
        String tenantCode,
        String sourceCode,
        String sourceNo,
        int sourceVersion,
        String status
    ) {
        int inserted = jdbcTemplate.update("""
            INSERT IGNORE INTO external_document
              (tenant_code, source_code, source_no, current_version, document_status,
               current_voucher_id, management_mode)
            VALUES (?, ?, ?, ?, ?, NULL, 'EXTERNAL_MANAGED')
            """,
            tenantCode, sourceCode, sourceNo, sourceVersion, status
        );
        ExternalDocumentAggregate aggregate = jdbcTemplate.query(
            SELECT_COLUMNS + " WHERE tenant_code = ? AND source_code = ? AND source_no = ? FOR UPDATE",
            (resultSet, rowNumber) -> map(resultSet),
            tenantCode,
            sourceCode,
            sourceNo
        ).stream().findFirst().orElseThrow(() -> new IllegalStateException("External document claim failed."));
        return new InitialClaim(aggregate, inserted == 1);
    }

    @Override
    public Optional<ExternalDocumentAggregate> findAggregate(
        String tenantCode,
        String sourceCode,
        String sourceNo
    ) {
        return jdbcTemplate.query(
            SELECT_COLUMNS + " WHERE tenant_code = ? AND source_code = ? AND source_no = ?",
            (resultSet, rowNumber) -> map(resultSet),
            tenantCode,
            sourceCode,
            sourceNo
        ).stream().findFirst();
    }

    @Override
    public Optional<ExternalDocumentAggregate> findAggregateForUpdate(
        String tenantCode,
        String sourceCode,
        String sourceNo
    ) {
        return jdbcTemplate.query(
            SELECT_COLUMNS + " WHERE tenant_code = ? AND source_code = ? AND source_no = ? FOR UPDATE",
            (resultSet, rowNumber) -> map(resultSet),
            tenantCode,
            sourceCode,
            sourceNo
        ).stream().findFirst();
    }

    @Override
    public Optional<ExternalDocumentAggregate> findById(long id) {
        return jdbcTemplate.query(
            SELECT_COLUMNS + " WHERE id = ?",
            (resultSet, rowNumber) -> map(resultSet),
            id
        ).stream().findFirst();
    }

    @Override
    public java.util.List<ExternalDocumentAggregate> findByTenant(String tenantCode) {
        return jdbcTemplate.query(
            SELECT_COLUMNS + " WHERE tenant_code = ? ORDER BY update_time DESC, id DESC",
            (resultSet, rowNumber) -> map(resultSet),
            tenantCode
        );
    }

    @Override
    public Optional<ExternalDocumentAggregate> findByVoucherId(long voucherId, String tenantCode) {
        return jdbcTemplate.query("""
            SELECT DISTINCT d.id, d.tenant_code, d.source_code, d.source_no,
                   d.current_version, d.document_status, d.current_voucher_id,
                   d.update_time, d.management_mode
            FROM external_document d
            LEFT JOIN external_document_version v ON v.document_id = d.id
            LEFT JOIN external_voucher_link l ON l.document_version_id = v.id
            WHERE d.tenant_code = ? AND (d.current_voucher_id = ? OR l.voucher_id = ?)
            ORDER BY d.id
            LIMIT 1
            """, (resultSet, rowNumber) -> map(resultSet), tenantCode, voucherId, voucherId)
            .stream().findFirst();
    }

    @Override
    public boolean compareAndSetVersion(
        long id,
        int expectedVersion,
        int nextVersion,
        String nextStatus,
        Long currentVoucherId
    ) {
        return jdbcTemplate.update("""
            UPDATE external_document
            SET current_version = ?, document_status = ?, current_voucher_id = ?
            WHERE id = ? AND current_version = ?
        """, nextVersion, nextStatus, currentVoucherId, id, expectedVersion) == 1;
    }

    @Override
    public boolean completeInitialVoucher(long id, long voucherId) {
        return jdbcTemplate.update("""
            UPDATE external_document
            SET current_voucher_id = ?
            WHERE id = ? AND current_version = 1 AND current_voucher_id IS NULL
            """, voucherId, id) == 1;
    }

    @Override
    public boolean compareAndSetState(long id, int expectedVersion, String expectedState, String nextState) {
        return jdbcTemplate.update("""
            UPDATE external_document
            SET document_status = ?
            WHERE id = ? AND current_version = ? AND document_status = ?
            """, nextState, id, expectedVersion, expectedState) == 1;
    }

    @Override
    public boolean updateManagement(long id, String managementMode, String nextState) {
        return jdbcTemplate.update("""
            UPDATE external_document
            SET management_mode = ?, document_status = ?
            WHERE id = ?
            """, managementMode, nextState, id) == 1;
    }

    private ExternalDocumentAggregate map(java.sql.ResultSet resultSet) throws java.sql.SQLException {
        long voucherId = resultSet.getLong("current_voucher_id");
        Long currentVoucherId = resultSet.wasNull() ? null : voucherId;
        return new ExternalDocumentAggregate(
            resultSet.getLong("id"),
            resultSet.getString("tenant_code"),
            resultSet.getString("source_code"),
            resultSet.getString("source_no"),
            resultSet.getInt("current_version"),
            resultSet.getString("document_status"),
            currentVoucherId,
            resultSet.getTimestamp("update_time").toLocalDateTime(),
            resultSet.getString("management_mode")
        );
    }

    private static final String SELECT_COLUMNS = """
        SELECT id, tenant_code, source_code, source_no, current_version,
               document_status, current_voucher_id, update_time, management_mode
        FROM external_document
        """;
}
