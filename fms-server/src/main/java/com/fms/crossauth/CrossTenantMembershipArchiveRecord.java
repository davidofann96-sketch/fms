package com.fms.crossauth;

import java.util.List;

/** 归档中的单条 user_tenant 成员关系；不包含密码、凭据或其他企业业务数据。 */
public record CrossTenantMembershipArchiveRecord(
    long userId,
    String username,
    String tenantCode,
    String defaultTenantCode,
    List<String> roleCodes,
    boolean enabled,
    boolean deleted,
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Long tenantId
) {
    public CrossTenantMembershipArchiveRecord(long userId, String username, String tenantCode, String defaultTenantCode,
            List<String> roleCodes, boolean enabled, boolean deleted) {
        this(userId, username, tenantCode, defaultTenantCode, roleCodes, enabled, deleted, null);
    }

    public CrossTenantMembershipArchiveRecord {
        roleCodes = (roleCodes == null ? List.<String>of() : roleCodes.stream().sorted().toList());
    }
}
