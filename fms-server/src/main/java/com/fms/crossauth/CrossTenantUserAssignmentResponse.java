package com.fms.crossauth;

import java.util.Set;

public record CrossTenantUserAssignmentResponse(long userId, Set<CrossTenantPermission> permissions) { }
