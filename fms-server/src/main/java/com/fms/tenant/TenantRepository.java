package com.fms.tenant;

import java.util.List;
import java.util.Optional;

public interface TenantRepository {
    boolean existsByCode(String tenantCode);

    TenantRecord save(TenantRecord tenant);

    Optional<TenantRecord> findByCode(String tenantCode);

    /** 旧权威切换前沿用同一记录；关系型实现切换时仅查询公共目录。 */
    default Optional<TenantDirectoryInfo> findDirectoryByCode(String tenantCode) {
        return findByCode(tenantCode)
            .map(tenant -> new TenantDirectoryInfo(tenant.tenantCode(), tenant.tenantName(), tenant.status()));
    }

    Optional<TenantStatus> findStatusByCode(String tenantCode);

    List<TenantRecord> findAll();

    void delete(String tenantCode);

    void clear();
}
