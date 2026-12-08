import type { CrossAuthorizationPermission, CrossAuthorizationPermissionScope } from '../api/p1'

export function grantedPermissionScopes(
  permissions: CrossAuthorizationPermission[],
  permissionScopes: CrossAuthorizationPermissionScope[] | undefined,
  fallbackScopes: CrossAuthorizationPermissionScope[]
): CrossAuthorizationPermissionScope[] {
  const scopes = permissionScopes?.length ? permissionScopes : fallbackScopes
  return scopes.filter((scope) => permissions.includes(scope.code))
}
