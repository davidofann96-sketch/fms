package com.fms.auth;

/** 当前本人资料与角色联合结果的原始载体；完整校验与授权解释尚未实现。 */
record TenantRolePermissionFactsRow(
    Long userId,
    byte[] username,
    String realName,
    String phone,
    String email,
    String roleCodesJson,
    String permissionsSnapshotJson,
    String dataScopeSnapshot,
    Integer userEnabled,
    Integer userDeleted,
    Long createdBy,
    Long roleId,
    byte[] roleCode,
    String roleDataScope,
    String rolePermissionsJson,
    Integer roleEnabled,
    Long roleRevision
) {
    @Override
    public String toString() {
        return "TenantRolePermissionFactsRow[原事实已隐藏]";
    }
}
