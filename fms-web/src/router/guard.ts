export interface RouteAccessInput {
  requiresAuth?: boolean
  permissions?: string[]
  token?: string | null
  storedPermissions?: string | null
  forceChangePassword?: boolean
  forceChangeAllowed?: boolean
}

export type RouteAccessDecision = true | '/login' | '/403' | '/change-password'

export function evaluateRouteAccess(input: RouteAccessInput): RouteAccessDecision {
  if (input.requiresAuth && !input.token) {
    return '/login'
  }
  if (input.requiresAuth && input.forceChangePassword && !input.forceChangeAllowed) {
    return '/change-password'
  }

  const routePermissions = input.permissions ?? []
  if (routePermissions.length === 0) {
    return true
  }

  const storedPermissions = parseStoredPermissions(input.storedPermissions)
  const allowed = routePermissions.some((permission) => storedPermissions.includes(permission))
  return allowed ? true : '/403'
}

function parseStoredPermissions(value: string | null | undefined) {
  if (!value) {
    return []
  }
  try {
    const parsed = JSON.parse(value)
    return Array.isArray(parsed) ? parsed.filter((item): item is string => typeof item === 'string') : []
  } catch {
    return []
  }
}
