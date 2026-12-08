package com.fms.external;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("external-in-memory")
class InMemoryExternalDocumentAggregateRepository implements ExternalDocumentAggregateRepository {
    private final AtomicLong ids = new AtomicLong();
    private final ConcurrentHashMap<Long, ExternalDocumentAggregate> documents = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> documentKeys = new ConcurrentHashMap<>();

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
    public synchronized ExternalDocumentAggregate create(
        String tenantCode,
        String sourceCode,
        String sourceNo,
        int sourceVersion,
        String status,
        Long currentVoucherId
    ) {
        String key = key(tenantCode, sourceCode, sourceNo);
        if (documentKeys.containsKey(key)) {
            throw new IllegalStateException("External document already exists.");
        }
        long id = ids.incrementAndGet();
        ExternalDocumentAggregate document = new ExternalDocumentAggregate(
            id,
            tenantCode,
            sourceCode,
            sourceNo,
            sourceVersion,
            status,
            currentVoucherId,
            LocalDateTime.now(),
            "EXTERNAL_MANAGED"
        );
        documents.put(id, document);
        documentKeys.put(key, id);
        return document;
    }

    @Override
    public synchronized InitialClaim claimInitial(
        String tenantCode,
        String sourceCode,
        String sourceNo,
        int sourceVersion,
        String status
    ) {
        String key = key(tenantCode, sourceCode, sourceNo);
        Long existingId = documentKeys.get(key);
        if (existingId != null) {
            return new InitialClaim(documents.get(existingId), false);
        }
        long id = ids.incrementAndGet();
        ExternalDocumentAggregate document = new ExternalDocumentAggregate(
            id,
            tenantCode,
            sourceCode,
            sourceNo,
            sourceVersion,
            status,
            null,
            LocalDateTime.now(),
            "EXTERNAL_MANAGED"
        );
        documents.put(id, document);
        documentKeys.put(key, id);
        return new InitialClaim(document, true);
    }

    @Override
    public Optional<ExternalDocumentAggregate> findAggregate(
        String tenantCode,
        String sourceCode,
        String sourceNo
    ) {
        Long id = documentKeys.get(key(tenantCode, sourceCode, sourceNo));
        return id == null ? Optional.empty() : findById(id);
    }

    @Override
    public synchronized Optional<ExternalDocumentAggregate> findAggregateForUpdate(
        String tenantCode,
        String sourceCode,
        String sourceNo
    ) {
        return findAggregate(tenantCode, sourceCode, sourceNo);
    }

    @Override
    public Optional<ExternalDocumentAggregate> findById(long id) {
        return Optional.ofNullable(documents.get(id));
    }

    @Override
    public List<ExternalDocumentAggregate> findByTenant(String tenantCode) {
        return documents.values().stream()
            .filter(document -> Objects.equals(document.tenantCode(), tenantCode))
            .sorted(Comparator.comparing(ExternalDocumentAggregate::updateTime).reversed()
                .thenComparing(ExternalDocumentAggregate::id, Comparator.reverseOrder()))
            .toList();
    }

    @Override
    public Optional<ExternalDocumentAggregate> findByVoucherId(long voucherId, String tenantCode) {
        return documents.values().stream()
            .filter(document -> Objects.equals(document.tenantCode(), tenantCode))
            .filter(document -> document.currentVoucherId() != null && document.currentVoucherId() == voucherId)
            .findFirst();
    }

    @Override
    public synchronized boolean compareAndSetVersion(
        long id,
        int expectedVersion,
        int nextVersion,
        String nextStatus,
        Long currentVoucherId
    ) {
        ExternalDocumentAggregate current = documents.get(id);
        if (current == null || current.currentVersion() != expectedVersion) {
            return false;
        }
        documents.put(id, updated(current, nextVersion, nextStatus, currentVoucherId, current.managementMode()));
        return true;
    }

    @Override
    public synchronized boolean completeInitialVoucher(long id, long voucherId) {
        ExternalDocumentAggregate current = documents.get(id);
        if (current == null || current.currentVersion() != 1 || current.currentVoucherId() != null) {
            return false;
        }
        documents.put(id, updated(current, current.currentVersion(), current.documentStatus(),
            voucherId, current.managementMode()));
        return true;
    }

    @Override
    public synchronized boolean compareAndSetState(
        long id,
        int expectedVersion,
        String expectedState,
        String nextState
    ) {
        ExternalDocumentAggregate current = documents.get(id);
        if (current == null || current.currentVersion() != expectedVersion
            || !Objects.equals(current.documentStatus(), expectedState)) {
            return false;
        }
        documents.put(id, updated(current, current.currentVersion(), nextState,
            current.currentVoucherId(), current.managementMode()));
        return true;
    }

    @Override
    public synchronized boolean updateManagement(long id, String managementMode, String nextState) {
        ExternalDocumentAggregate current = documents.get(id);
        if (current == null) {
            return false;
        }
        documents.put(id, updated(current, current.currentVersion(), nextState,
            current.currentVoucherId(), managementMode));
        return true;
    }

    private ExternalDocumentAggregate updated(
        ExternalDocumentAggregate current,
        int version,
        String status,
        Long voucherId,
        String managementMode
    ) {
        return new ExternalDocumentAggregate(
            current.id(),
            current.tenantCode(),
            current.sourceCode(),
            current.sourceNo(),
            version,
            status,
            voucherId,
            LocalDateTime.now(),
            managementMode
        );
    }

    private String key(String tenantCode, String sourceCode, String sourceNo) {
        return tenantCode + "|" + sourceCode + "|" + sourceNo;
    }
}
