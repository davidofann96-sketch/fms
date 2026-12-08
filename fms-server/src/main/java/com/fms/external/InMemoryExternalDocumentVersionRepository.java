package com.fms.external;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("external-in-memory")
class InMemoryExternalDocumentVersionRepository implements ExternalDocumentVersionRepository {
    private final AtomicLong ids = new AtomicLong();
    private final ConcurrentHashMap<Long, ExternalDocumentVersion> versions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> versionKeys = new ConcurrentHashMap<>();

    @Override
    public synchronized ExternalDocumentVersion save(ExternalDocumentVersionDraft draft) {
        String key = key(draft.documentId(), draft.sourceVersion());
        if (versionKeys.containsKey(key)) {
            throw new IllegalStateException("External document version already exists.");
        }
        long id = ids.incrementAndGet();
        ExternalDocumentVersion version = new ExternalDocumentVersion(
            id,
            draft.documentId(),
            draft.sourceVersion(),
            draft.requestEventId(),
            draft.documentType(),
            draft.schemaVersion(),
            draft.businessDate(),
            draft.amount(),
            draft.taxAmount(),
            draft.normalizedPayload(),
            draft.ruleSnapshot(),
            draft.subjectSnapshot(),
            draft.mappingSnapshot(),
            LocalDateTime.now()
        );
        versions.put(id, version);
        versionKeys.put(key, id);
        return version;
    }

    @Override
    public Optional<ExternalDocumentVersion> find(long documentId, int sourceVersion) {
        Long id = versionKeys.get(key(documentId, sourceVersion));
        return id == null ? Optional.empty() : findById(id);
    }

    @Override
    public Optional<ExternalDocumentVersion> findById(long id) {
        return Optional.ofNullable(versions.get(id));
    }

    @Override
    public List<ExternalDocumentVersion> findByDocumentId(long documentId) {
        return versions.values().stream()
            .filter(version -> version.documentId() == documentId)
            .sorted(Comparator.comparingInt(ExternalDocumentVersion::sourceVersion)
                .thenComparing(ExternalDocumentVersion::id))
            .toList();
    }

    private String key(long documentId, int sourceVersion) {
        return documentId + "|" + sourceVersion;
    }
}
