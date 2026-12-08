package com.fms.businessvoucher;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!test")
public class InMemoryBusinessVoucherLinkRepository implements BusinessVoucherLinkRepository {
    private final Map<Long, BusinessVoucherLink> rows = new LinkedHashMap<>();
    private long sequence;

    @Override public synchronized long nextId() { return ++sequence; }
    @Override public synchronized BusinessVoucherLink save(BusinessVoucherLink link) { sequence = Math.max(sequence, link.linkId()); rows.put(link.linkId(), link); return link; }
    @Override public synchronized Optional<BusinessVoucherLink> findByBusiness(String tenantCode, String businessType, long businessId, String businessAction) {
        return rows.values().stream().filter(row -> row.tenantCode().equals(tenantCode)
            && row.businessType().equals(businessType) && row.businessId() == businessId
            && row.businessAction().equals(businessAction)).findFirst();
    }
    @Override public synchronized Optional<BusinessVoucherLink> findByVoucherId(long voucherId) {
        return rows.values().stream().filter(row -> row.voucherId() == voucherId).findFirst();
    }
    @Override public synchronized void delete(long linkId) { rows.remove(linkId); }
    @Override public synchronized boolean existsByTenant(String tenantCode) {
        return rows.values().stream().anyMatch(row -> tenantCode.equals(row.tenantCode()));
    }
}
