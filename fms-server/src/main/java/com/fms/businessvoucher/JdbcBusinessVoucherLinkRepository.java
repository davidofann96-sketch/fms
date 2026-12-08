package com.fms.businessvoucher;

import com.fms.persistence.JdbcJsonStateStore;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("test")
class JdbcBusinessVoucherLinkRepository extends InMemoryBusinessVoucherLinkRepository {
    private static final String NS = "business-voucher-link";
    private final JdbcJsonStateStore store;

    JdbcBusinessVoucherLinkRepository(JdbcJsonStateStore store) {
        this.store = store;
    }

    @Override
    public synchronized BusinessVoucherLink save(BusinessVoucherLink link) {
        BusinessVoucherLink saved = super.save(link);
        store.save(NS, Long.toString(link.linkId()), saved);
        return saved;
    }

    @Override
    public Optional<BusinessVoucherLink> findByBusiness(
        String tenantCode, String businessType, long businessId, String businessAction
    ) {
        return store.loadByTenant(NS, tenantCode, BusinessVoucherLink.class).stream()
            .filter(link -> businessType.equals(link.businessType()))
            .filter(link -> businessId == link.businessId())
            .filter(link -> businessAction.equals(link.businessAction()))
            .findFirst();
    }

    @Override
    public Optional<BusinessVoucherLink> findByVoucherId(long voucherId) {
        return store.loadAll(NS, BusinessVoucherLink.class).stream()
            .filter(link -> voucherId == link.voucherId())
            .findFirst();
    }

    @Override
    public synchronized void delete(long linkId) {
        super.delete(linkId);
        store.delete(NS, Long.toString(linkId));
    }

    @Override
    public boolean existsByTenant(String tenantCode) {
        return !store.loadByTenant(NS, tenantCode, BusinessVoucherLink.class).isEmpty();
    }
}
