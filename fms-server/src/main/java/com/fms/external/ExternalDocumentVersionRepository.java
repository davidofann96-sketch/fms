package com.fms.external;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

interface ExternalDocumentVersionRepository {
    ExternalDocumentVersion save(ExternalDocumentVersionDraft draft);

    Optional<ExternalDocumentVersion> find(long documentId, int sourceVersion);

    Optional<ExternalDocumentVersion> findById(long id);

    List<ExternalDocumentVersion> findByDocumentId(long documentId);

    record ExternalDocumentVersionDraft(
        long documentId,
        int sourceVersion,
        long requestEventId,
        String documentType,
        int schemaVersion,
        LocalDate businessDate,
        BigDecimal amount,
        BigDecimal taxAmount,
        String normalizedPayload,
        String ruleSnapshot,
        String subjectSnapshot,
        String mappingSnapshot
    ) {
    }

    record ExternalDocumentVersion(
        long id,
        long documentId,
        int sourceVersion,
        long requestEventId,
        String documentType,
        int schemaVersion,
        LocalDate businessDate,
        BigDecimal amount,
        BigDecimal taxAmount,
        String normalizedPayload,
        String ruleSnapshot,
        String subjectSnapshot,
        String mappingSnapshot,
        LocalDateTime createTime
    ) {
    }
}
