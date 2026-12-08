package com.fms.crossauth;

/** 13本次成员分页的固定列，不含认证或联系方式。 */
public record CrossTenantEligibleUserRow(Long total, Long userId, String userDisplay,
        Long assignmentRevision, String assignmentState, String assignmentVersion, String assignedPermissions) { }
