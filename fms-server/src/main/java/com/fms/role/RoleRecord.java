package com.fms.role;

import java.util.List;

public record RoleRecord(
    long roleId,
    String tenantCode,
    String roleCode,
    String roleName,
    DataScope dataScope,
    List<String> permissions,
    boolean preset,
    boolean enabled,
    Long revision,
    String remark
) {
    public RoleRecord(long roleId, String tenantCode, String roleCode, String roleName, DataScope dataScope,
            List<String> permissions, boolean preset, boolean enabled, Long revision) {
        this(roleId, tenantCode, roleCode, roleName, dataScope, permissions, preset, enabled, revision, null);
    }
    public RoleRecord(long roleId, String tenantCode, String roleCode, String roleName, DataScope dataScope,
            List<String> permissions, boolean preset, boolean enabled) {
        this(roleId, tenantCode, roleCode, roleName, dataScope, permissions, preset, enabled, null);
    }
    RoleResponse toResponse() {
        return new RoleResponse(roleId, tenantCode, roleCode, roleName, dataScope, permissions, preset, enabled,
            revision == null ? null : revision.toString(), remark);
    }
}
