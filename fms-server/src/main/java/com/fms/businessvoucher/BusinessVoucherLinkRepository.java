package com.fms.businessvoucher;

import java.util.Optional;

public interface BusinessVoucherLinkRepository {
    long nextId();
    BusinessVoucherLink save(BusinessVoucherLink link);
    Optional<BusinessVoucherLink> findByBusiness(String tenantCode, String businessType, long businessId, String businessAction);
    Optional<BusinessVoucherLink> findByVoucherId(long voucherId);
    void delete(long linkId);

    /** 是否存在该租户的任一业务凭证链接；查询必须限定 tenantCode。 */
    boolean existsByTenant(String tenantCode);
}
