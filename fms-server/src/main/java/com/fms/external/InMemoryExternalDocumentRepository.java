package com.fms.external;

import java.util.Map;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("external-in-memory")
class InMemoryExternalDocumentRepository implements ExternalDocumentRepository {
    private final AtomicLong ids = new AtomicLong();
    private final Map<String, ExternalDocumentRecord> documents = new ConcurrentHashMap<>();
    public long nextId() { return ids.incrementAndGet(); }
    public ExternalDocumentRecord save(ExternalDocumentRecord document) {
        ids.accumulateAndGet(document.documentId(), Math::max);
        documents.put(key(document.tenantCode(), document.source(), document.sourceNo()), document);
        return document;
    }
    public Optional<ExternalDocumentRecord> find(String tenantCode, String source, String sourceNo) {
        return Optional.ofNullable(documents.get(key(tenantCode, source, sourceNo)));
    }
    public Optional<ExternalDocumentRecord> findByVoucherId(long voucherId) { return documents.values().stream().filter(item -> item.voucherId() == voucherId).findFirst(); }
    @Override
    public Optional<ExternalDocumentRecord> findByVoucherId(long voucherId, String tenantCode) {
        return documents.values().stream()
            .filter(item -> item.voucherId() == voucherId && item.tenantCode().equals(tenantCode))
            .findFirst();
    }
    public List<ExternalDocumentRecord> findByTenant(String tenantCode) { return documents.values().stream().filter(item -> item.tenantCode().equals(tenantCode)).toList(); }
    private String key(String tenantCode, String source, String sourceNo) { return tenantCode + "|" + source + "|" + sourceNo; }
}
