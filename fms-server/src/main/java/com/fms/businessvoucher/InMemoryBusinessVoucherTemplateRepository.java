package com.fms.businessvoucher;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!test")
public class InMemoryBusinessVoucherTemplateRepository implements BusinessVoucherTemplateRepository {
    private final Map<Long, BusinessVoucherTemplate> templates = new LinkedHashMap<>();
    private final Map<Long, VoucherGenerationSnapshot> snapshotsByVoucher = new LinkedHashMap<>();
    private final Map<Long, VoucherTemplateChangeLog> changes = new LinkedHashMap<>();
    private long sequence;
    private long snapshotSequence;
    private long changeSequence;

    @Override
    public synchronized long nextId() {
        return ++sequence;
    }

    @Override
    public synchronized BusinessVoucherTemplate save(BusinessVoucherTemplate template) {
        sequence = Math.max(sequence, template.templateId());
        templates.put(template.templateId(), template);
        return template;
    }

    @Override
    public synchronized List<BusinessVoucherTemplate> findByTenant(String tenantCode) {
        return templates.values().stream()
            .filter(template -> template.tenantCode().equals(tenantCode))
            .toList();
    }

    @Override
    public synchronized Optional<BusinessVoucherTemplate> findById(long templateId) {
        return Optional.ofNullable(templates.get(templateId));
    }

    @Override
    public synchronized long nextSnapshotId() {
        return ++snapshotSequence;
    }

    @Override
    public synchronized VoucherGenerationSnapshot saveSnapshot(VoucherGenerationSnapshot snapshot) {
        snapshotSequence = Math.max(snapshotSequence, snapshot.snapshotId());
        snapshotsByVoucher.put(snapshot.voucherId(), snapshot);
        return snapshot;
    }

    @Override
    public synchronized Optional<VoucherGenerationSnapshot> findSnapshotByVoucherId(long voucherId) {
        return Optional.ofNullable(snapshotsByVoucher.get(voucherId));
    }

    @Override
    public synchronized List<VoucherGenerationSnapshot> findSnapshotsByTemplateId(long templateId) {
        return snapshotsByVoucher.values().stream()
            .filter(snapshot -> snapshot.templateId() == templateId)
            .toList();
    }

    @Override
    public synchronized long nextChangeId() {
        return ++changeSequence;
    }

    @Override
    public synchronized VoucherTemplateChangeLog saveChange(VoucherTemplateChangeLog changeLog) {
        changeSequence = Math.max(changeSequence, changeLog.changeId());
        changes.put(changeLog.changeId(), changeLog);
        return changeLog;
    }

    @Override
    public synchronized List<VoucherTemplateChangeLog> findChanges(long templateId) {
        return changes.values().stream()
            .filter(change -> change.templateId() == templateId)
            .toList();
    }

    @Override
    public synchronized boolean existsSnapshotByTenant(String tenantCode) {
        return snapshotsByVoucher.values().stream().anyMatch(snapshot -> tenantCode.equals(snapshot.tenantCode()));
    }
}
