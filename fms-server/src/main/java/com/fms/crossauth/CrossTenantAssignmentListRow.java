package com.fms.crossauth;

/** 13本人企业分配分页的固定列，不携带联系方式或认证数据。 */
public record CrossTenantAssignmentListRow(Long total, Long userId, String userDisplay,
        Long revision, String state, String version, String assignedPermissions) { }
