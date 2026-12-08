package com.fms.external;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("external-in-memory")
class InMemoryExternalVoucherLinkRepository implements ExternalVoucherLinkRepository {
    private final AtomicLong ids = new AtomicLong();
    private final ConcurrentHashMap<Long, ExternalVoucherLink> links = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> linkKeys = new ConcurrentHashMap<>();
    private final ExternalDocumentVersionRepository versions;

    InMemoryExternalVoucherLinkRepository() {
        this.versions = null;
    }

    @Autowired
    InMemoryExternalVoucherLinkRepository(ExternalDocumentVersionRepository versions) {
        this.versions = versions;
    }

    @Override
    public synchronized ExternalVoucherLink saveVoucherLink(long documentVersionId, long voucherId, String linkType) {
        String key = key(documentVersionId, voucherId, linkType);
        if (linkKeys.containsKey(key)) {
            throw new IllegalStateException("External voucher link already exists.");
        }
        long id = ids.incrementAndGet();
        ExternalVoucherLink link = new ExternalVoucherLink(
            id, documentVersionId, voucherId, linkType, LocalDateTime.now()
        );
        links.put(id, link);
        linkKeys.put(key, id);
        return link;
    }

    @Override
    public List<ExternalVoucherLink> findByDocumentVersionId(long documentVersionId) {
        return links.values().stream()
            .filter(link -> link.documentVersionId() == documentVersionId)
            .sorted(Comparator.comparingLong(ExternalVoucherLink::id))
            .toList();
    }

    @Override
    public List<ExternalVoucherLink> findByDocumentId(long documentId) {
        if (versions == null) {
            return List.of();
        }
        List<ExternalDocumentVersionRepository.ExternalDocumentVersion> documentVersions =
            versions.findByDocumentId(documentId);
        Set<Long> versionIds = documentVersions.stream()
            .map(ExternalDocumentVersionRepository.ExternalDocumentVersion::id)
            .collect(java.util.stream.Collectors.toSet());
        return links.values().stream()
            .filter(link -> versionIds.contains(link.documentVersionId()))
            .sorted(Comparator.comparingLong(ExternalVoucherLink::id))
            .toList();
    }

    @Override
    public Optional<ExternalVoucherLink> findByVoucherId(long voucherId) {
        return links.values().stream()
            .filter(link -> link.voucherId() == voucherId)
            .max(Comparator.comparingLong(ExternalVoucherLink::id));
    }

    private String key(long documentVersionId, long voucherId, String linkType) {
        return documentVersionId + "|" + voucherId + "|" + Objects.toString(linkType, "");
    }
}
