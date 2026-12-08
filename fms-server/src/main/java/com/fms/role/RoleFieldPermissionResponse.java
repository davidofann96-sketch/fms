package com.fms.role;

/** 已登记业务字段与当前显式规则；缺规则以 null 表示，不推定默认权限。 */
public record RoleFieldPermissionResponse(String resourceCode, String resourceName, String fieldCode,
        String fieldName, String accessLevel, String revision) { }
