package com.fms.crossauth;

/** 面向业务用户展示的授权范围说明；不把应用技术权限码暴露给用户。 */
public record CrossTenantPermissionScope(
    String code,
    String name,
    String description,
    boolean available
) {
}
