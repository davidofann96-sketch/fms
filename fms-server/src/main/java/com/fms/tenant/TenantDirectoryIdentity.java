package com.fms.tenant;

import java.time.LocalDateTime;
import java.util.Objects;

/** 公共目录与当前生命周期身份的共同校验；不授予业务或维护写入权限。 */
record TenantDirectoryIdentity(Long id, String tenantCode, String status,
        Long fenceId, String fenceCode, String fenceKey, String fenceStatus,
        Long registryId, String registryCode, LocalDateTime retiredAt, Integer activeIdentityCount) {
    static String keyFor(String tenantCode) { return "tenant:" + tenantCode; }

    void requireConsistent() {
        try {
            TenantCodeValidator.requireValid(tenantCode);
            TenantStatus.valueOf(status);
        } catch (RuntimeException invalid) {
            throw new TenantLifecycleFenceException("公共企业目录身份或状态无效");
        }
        if (id == null || id <= 0 || !id.equals(fenceId) || !id.equals(registryId)
            || !tenantCode.equals(fenceCode) || !tenantCode.equals(registryCode)
            || !keyFor(tenantCode).equals(fenceKey)
            || !status.equals(fenceStatus) || retiredAt != null
            || !Objects.equals(1, activeIdentityCount)) {
            throw new TenantLifecycleFenceException("公共企业目录与生命周期身份不一致");
        }
    }
}
