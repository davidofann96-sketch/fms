package com.fms.crossauth;

import java.util.Set;

record CrossTenantUserPermissionState(long authorizationId, long userId, Set<CrossTenantPermission> permissions) {
}
