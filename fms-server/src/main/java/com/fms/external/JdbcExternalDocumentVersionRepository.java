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
class JdbcExternalDocumentVersionRepository implements ExternalDocumentVersionRepository {
    private final JdbcTemplate jdbcTemplate;

    JdbcExternalDocumentVersionRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public ExternalDocumentVersion save(ExternalDocumentVersionDraft draft) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO external_document_version
                  (document_id, source_version, request_event_id, doc_type, schema_version,
                   biz_date, amount, tax_amount, normalized_payload, rule_snapshot,
                   subject_snapshot, mapping_snapshot)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, draft.documentId());
            statement.setInt(2, draft.sourceVersion());
            statement.setLong(3, draft.requestEventId());
            statement.setString(4, draft.documentType());
            statement.setInt(5, draft.schemaVersion());
            statement.setObject(6, draft.businessDate());
            statement.setBigDecimal(7, draft.amount());
            statement.setBigDecimal(8, draft.taxAmount());
            statement.setString(9, draft.normalizedPayload());
            statement.setString(10, draft.ruleSnapshot());
            statement.setString(11, draft.subjectSnapshot());
            statement.setString(12, draft.mappingSnapshot());
            return statement;
        }, keyHolder);
        Number id = keyHolder.getKey();
        if (id == null) {
            throw new IllegalStateException("External document version id was not generated.");
        }
        return findById(id.longValue()).orElseThrow();
    }

    @Override
    public Optional<ExternalDocumentVersion> find(long documentId, int sourceVersion) {
        return jdbcTemplate.query(
            SELECT_COLUMNS + " WHERE document_id = ? AND source_version = ?",
            (resultSet, rowNumber) -> map(resultSet),
            documentId,
            sourceVersion
        ).stream().findFirst();
    }

    @Override
    public Optional<ExternalDocumentVersion> findById(long id) {
        return jdbcTemplate.query(
            SELECT_COLUMNS + " WHERE id = ?",
            (resultSet, rowNumber) -> map(resultSet),
            id
        ).stream().findFirst();
    }

    @Override
    public List<ExternalDocumentVersion> findByDocumentId(long documentId) {
        return jdbcTemplate.query(
            SELECT_COLUMNS + " WHERE document_id = ? ORDER BY source_version, id",
            (resultSet, rowNumber) -> map(resultSet),
            documentId
        );
    }

    private ExternalDocumentVersion map(java.sql.ResultSet resultSet) throws java.sql.SQLException {
        return new ExternalDocumentVersion(
            resultSet.getLong("id"),
            resultSet.getLong("document_id"),
            resultSet.getInt("source_version"),
            resultSet.getLong("request_event_id"),
            resultSet.getString("doc_type"),
            resultSet.getInt("schema_version"),
            resultSet.getObject("biz_date", java.time.LocalDate.class),
            resultSet.getBigDecimal("amount"),
            resultSet.getBigDecimal("tax_amount"),
            resultSet.getString("normalized_payload"),
            resultSet.getString("rule_snapshot"),
            resultSet.getString("subject_snapshot"),
            resultSet.getString("mapping_snapshot"),
            resultSet.getTimestamp("create_time").toLocalDateTime()
        );
    }

    private static final String SELECT_COLUMNS = """
        SELECT id, document_id, source_version, request_event_id, doc_type,
               schema_version, biz_date, amount, tax_amount, normalized_payload,
               rule_snapshot, subject_snapshot, mapping_snapshot, create_time
        FROM external_document_version
        """;
}
