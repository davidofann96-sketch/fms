export function hasStoredPermission(permission: string) {
  try {
    const permissions = JSON.parse(window.localStorage.getItem('fms_permissions') || '[]') as unknown
    return Array.isArray(permissions) && permissions.includes(permission)
  } catch {
    return false
  }
}

export function hasAnyStoredPermission(permissions: readonly string[]) {
  return permissions.some((permission) => hasStoredPermission(permission))
}
