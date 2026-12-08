package com.fms.asset;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!test")
public class InMemoryFixedAssetAttachmentRepository implements FixedAssetAttachmentRepository {
    private final Map<Long, AssetAttachment> attachments = new LinkedHashMap<>();
    private long sequence;

    @Override
    public synchronized long nextId() {
        return ++sequence;
    }

    @Override
    public synchronized AssetAttachment save(AssetAttachment attachment) {
        sequence = Math.max(sequence, attachment.attachmentId());
        attachments.put(attachment.attachmentId(), attachment);
        return attachment;
    }

    @Override
    public synchronized List<AssetAttachment> findByAsset(long assetId) {
        return attachments.values().stream().filter(item -> item.assetId() == assetId).toList();
    }

    @Override
    public synchronized Optional<AssetAttachment> findById(long attachmentId) {
        return Optional.ofNullable(attachments.get(attachmentId));
    }

    @Override
    public synchronized void delete(long attachmentId) {
        attachments.remove(attachmentId);
    }
}
