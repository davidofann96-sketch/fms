package com.fms.role;

import com.fms.role.RoleUpdateRequest.FieldSetting;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;

public record RoleCreateRequest(
    @NotBlank String roleCode,
    @NotBlank String roleName,
    String copyFromRoleCode,
    @NotNull DataScope dataScope,
    List<String> permissions,
    List<@Valid FieldSetting> fieldPermissions,
    String expectedCopyRoleRevision,
    Boolean adjustCopy,
    String remark
) {
    public RoleCreateRequest(String roleCode, String roleName, String copyFromRoleCode, DataScope dataScope,
            List<String> permissions, List<FieldSetting> fieldPermissions, String expectedCopyRoleRevision, Boolean adjustCopy) {
        this(roleCode, roleName, copyFromRoleCode, dataScope, permissions, fieldPermissions, expectedCopyRoleRevision,
            adjustCopy, null);
    }
    public RoleCreateRequest(String roleCode, String roleName, String copyFromRoleCode,
            DataScope dataScope, List<String> permissions) {
        this(roleCode, roleName, copyFromRoleCode, dataScope, permissions, null, null, null);
    }
}
