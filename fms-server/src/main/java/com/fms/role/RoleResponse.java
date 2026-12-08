package com.fms.role;

import java.util.List;

public record RoleResponse(
    long roleId,
    String tenantCode,
    String roleCode,
    String roleName,
    DataScope dataScope,
    List<String> permissions,
    boolean preset,
    boolean enabled,
    String revision,
    String remark,
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Long memberCount
) {
    public RoleResponse(long roleId, String tenantCode, String roleCode, String roleName, DataScope dataScope,
            List<String> permissions, boolean preset, boolean enabled, String revision, String remark) {
        this(roleId, tenantCode, roleCode, roleName, dataScope, permissions, preset, enabled, revision, remark, null);
    }

    RoleResponse(RoleRecord role, long memberCount) {
        this(role.roleId(), role.tenantCode(), role.roleCode(), role.roleName(), role.dataScope(), role.permissions(),
            role.preset(), role.enabled(), role.revision() == null ? null : role.revision().toString(), role.remark(), memberCount);
    }
}
