package com.fms.external;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("external-in-memory")
class InMemoryExternalAttachmentDeleteAuthorizationRepository
    implements ExternalAttachmentDeleteAuthorizationRepository {
    private final AtomicLong envelopeSequence = new AtomicLong();
    private final AtomicLong itemSequence = new AtomicLong();
    private final ConcurrentHashMap<Long, ExternalAttachmentDeleteAuthorizationRecord> envelopes =
        new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, ExternalAttachmentDeleteAuthorizationItemRecord> items =
        new ConcurrentHashMap<>();

    @Override
    public synchronized ExternalAttachmentDeleteAuthorizationRecord saveEnvelope(
        ExternalAttachmentDeleteAuthorizationRecord envelope
    ) {
        if (envelope == null || envelope.operationId() == null || envelope.operationId().isBlank()) {
            throw new IllegalArgumentException("授权信封操作标识不能为空");
        }
        if (findByOperationId(envelope.operationId()).isPresent()) {
            throw new IllegalStateException("授权信封操作标识已存在");
        }
        // Caller-provided IDs are non-authoritative input; append-only records
        // must always receive a fresh repository-owned ID.
        long id = envelopeSequence.incrementAndGet();
        ExternalAttachmentDeleteAuthorizationRecord saved = new ExternalAttachmentDeleteAuthorizationRecord(
            id, envelope.operationId(), envelope.operationType(), envelope.tenantId(), envelope.tenantCode(),
            envelope.fenceKey(), envelope.archiveSha256(), envelope.archiveStateDigest(),
            envelope.attachmentManifestSha256(), envelope.envelopeSha256(), envelope.attachmentCount(),
            envelope.createdAt()
        );
        envelopes.put(id, saved);
        return saved;
    }

    @Override
    public synchronized ExternalAttachmentDeleteAuthorizationItemRecord saveItem(
        ExternalAttachmentDeleteAuthorizationItemRecord item
    ) {
        if (item == null || item.authorizationId() <= 0) throw new IllegalArgumentException("授权项信封不能为空");
        boolean duplicate = items.values().stream().anyMatch(existing ->
            existing.authorizationId() == item.authorizationId()
                && (existing.attachmentId().equals(item.attachmentId())
                    || existing.objectKey().equals(item.objectKey()))
        );
        if (duplicate) throw new IllegalStateException("授权项已存在");
        // Caller-provided IDs are non-authoritative input; append-only records
        // must always receive a fresh repository-owned ID.
        long id = itemSequence.incrementAndGet();
        ExternalAttachmentDeleteAuthorizationItemRecord saved =
            new ExternalAttachmentDeleteAuthorizationItemRecord(
                id, item.authorizationId(), item.tenantId(), item.tenantCode(), item.sourceCode(),
                item.attachmentId(), item.objectKey(), item.fileSize(), item.sha256(), item.objectVersion(),
                item.objectMetadataDigest(), item.createdAt()
            );
        items.put(id, saved);
        return saved;
    }

    @Override
    public Optional<ExternalAttachmentDeleteAuthorizationRecord> findById(long id) {
        return Optional.ofNullable(envelopes.get(id));
    }

    @Override
    public Optional<ExternalAttachmentDeleteAuthorizationRecord> findByOperationId(String operationId) {
        return envelopes.values().stream()
            .filter(envelope -> envelope.operationId().equals(operationId)).findFirst();
    }

    @Override
    public Optional<ExternalAttachmentDeleteAuthorizationRecord> findLatestByTenant(String tenantCode) {
        return envelopes.values().stream()
            .filter(envelope -> envelope.tenantCode().equals(tenantCode))
            .max(Comparator.comparing(ExternalAttachmentDeleteAuthorizationRecord::id));
    }

    @Override
    public List<ExternalAttachmentDeleteAuthorizationItemRecord> findItems(long authorizationId) {
        return items.values().stream()
            .filter(item -> item.authorizationId() == authorizationId)
            .sorted(Comparator.comparing(ExternalAttachmentDeleteAuthorizationItemRecord::id))
            .toList();
    }
}
