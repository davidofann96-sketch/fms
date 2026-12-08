package com.fms.external;

import java.sql.PreparedStatement;
import java.sql.Statement;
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
class JdbcExternalVoucherLinkRepository implements ExternalVoucherLinkRepository {
    private final JdbcTemplate jdbcTemplate;

    JdbcExternalVoucherLinkRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public ExternalVoucherLink saveVoucherLink(long documentVersionId, long voucherId, String linkType) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO external_voucher_link (document_version_id, voucher_id, link_type)
                VALUES (?, ?, ?)
                """, Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, documentVersionId);
            statement.setLong(2, voucherId);
            statement.setString(3, linkType);
            return statement;
        }, keyHolder);
        Number id = keyHolder.getKey();
        if (id == null) {
            throw new IllegalStateException("External voucher link id was not generated.");
        }
        return findById(id.longValue());
    }

    @Override
    public List<ExternalVoucherLink> findByDocumentVersionId(long documentVersionId) {
        return jdbcTemplate.query("""
            SELECT id, document_version_id, voucher_id, link_type, create_time
            FROM external_voucher_link
            WHERE document_version_id = ?
            ORDER BY id
            """, (resultSet, rowNumber) -> map(resultSet), documentVersionId);
    }

    @Override
    public List<ExternalVoucherLink> findByDocumentId(long documentId) {
        return jdbcTemplate.query("""
            SELECT l.id, l.document_version_id, l.voucher_id, l.link_type, l.create_time
            FROM external_voucher_link l
            JOIN external_document_version v ON v.id = l.document_version_id
            WHERE v.document_id = ?
            ORDER BY v.source_version, l.id
            """, (resultSet, rowNumber) -> map(resultSet), documentId);
    }

    @Override
    public Optional<ExternalVoucherLink> findByVoucherId(long voucherId) {
        return jdbcTemplate.query("""
            SELECT id, document_version_id, voucher_id, link_type, create_time
            FROM external_voucher_link
            WHERE voucher_id = ?
            ORDER BY id DESC
            LIMIT 1
            """, (resultSet, rowNumber) -> map(resultSet), voucherId).stream().findFirst();
    }

    private ExternalVoucherLink findById(long id) {
        return jdbcTemplate.queryForObject("""
            SELECT id, document_version_id, voucher_id, link_type, create_time
            FROM external_voucher_link
            WHERE id = ?
            """, (resultSet, rowNumber) -> map(resultSet), id);
    }

    private ExternalVoucherLink map(java.sql.ResultSet resultSet) throws java.sql.SQLException {
        return new ExternalVoucherLink(
            resultSet.getLong("id"),
            resultSet.getLong("document_version_id"),
            resultSet.getLong("voucher_id"),
            resultSet.getString("link_type"),
            resultSet.getTimestamp("create_time").toLocalDateTime()
        );
    }
}
