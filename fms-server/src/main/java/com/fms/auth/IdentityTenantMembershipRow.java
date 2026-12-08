package com.fms.auth;

/** 固定公共成员目录的稳定ID投影。 */
public record IdentityTenantMembershipRow(Long tenantId, Integer enabled, Integer deleted) {
    public IdentityTenantMembershipRow {
        if (tenantId == null || tenantId <= 0
            || enabled == null || (enabled != 0 && enabled != 1)
            || deleted == null || (deleted != 0 && deleted != 1)) {
            throw new IllegalArgumentException("公共成员企业关系无效");
        }
    }
}
