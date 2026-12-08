package com.fms.businessvoucher;

import com.fms.persistence.JdbcJsonStateStore;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("test")
class JdbcBusinessVoucherTemplateRepository extends InMemoryBusinessVoucherTemplateRepository {
    private static final String TEMPLATE_NS = "business-voucher-template";
    private static final String SNAPSHOT_NS = "voucher-generation-snapshot";
    private static final String CHANGE_NS = "voucher-template-change";
    private final JdbcJsonStateStore store;

    JdbcBusinessVoucherTemplateRepository(JdbcJsonStateStore store) {
        this.store = store;
    }

    @Override
    public synchronized BusinessVoucherTemplate save(BusinessVoucherTemplate template) {
        BusinessVoucherTemplate saved = super.save(template);
        store.save(TEMPLATE_NS, Long.toString(template.templateId()), saved);
        return saved;
    }

    @Override
    public List<BusinessVoucherTemplate> findByTenant(String tenantCode) {
        return store.loadByTenant(TEMPLATE_NS, tenantCode, BusinessVoucherTemplate.class);
    }

    @Override
    public Optional<BusinessVoucherTemplate> findById(long templateId) {
        return store.loadByKey(TEMPLATE_NS, Long.toString(templateId), BusinessVoucherTemplate.class);
    }

    @Override
    public synchronized VoucherGenerationSnapshot saveSnapshot(VoucherGenerationSnapshot snapshot) {
        VoucherGenerationSnapshot saved = super.saveSnapshot(snapshot);
        store.save(SNAPSHOT_NS, Long.toString(snapshot.voucherId()), saved);
        return saved;
    }

    @Override
    public Optional<VoucherGenerationSnapshot> findSnapshotByVoucherId(long voucherId) {
        return store.loadByKey(SNAPSHOT_NS, Long.toString(voucherId), VoucherGenerationSnapshot.class);
    }

    @Override
    public List<VoucherGenerationSnapshot> findSnapshotsByTemplateId(long templateId) {
        return store.loadAll(SNAPSHOT_NS, VoucherGenerationSnapshot.class).stream()
            .filter(snapshot -> snapshot.templateId() == templateId)
            .toList();
    }

    @Override
    public synchronized VoucherTemplateChangeLog saveChange(VoucherTemplateChangeLog changeLog) {
        VoucherTemplateChangeLog saved = super.saveChange(changeLog);
        store.save(CHANGE_NS, Long.toString(changeLog.changeId()), saved);
        return saved;
    }

    @Override
    public List<VoucherTemplateChangeLog> findChanges(long templateId) {
        return store.loadAll(CHANGE_NS, VoucherTemplateChangeLog.class).stream()
            .filter(change -> change.templateId() == templateId)
            .toList();
    }

    @Override
    public boolean existsSnapshotByTenant(String tenantCode) {
        return !store.loadByTenant(SNAPSHOT_NS, tenantCode, VoucherGenerationSnapshot.class).isEmpty();
    }
}
