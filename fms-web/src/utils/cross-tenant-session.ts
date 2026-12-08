/**
 * Cross-tenant sessions are short-lived projections of the authenticated home
 * session.  Keep the home credentials intact and only replace the active
 * access token/tenant/permissions while the projection is active.
 */

export const HOME_SESSION_STORAGE_KEY = 'fms_home_session'
export const CROSS_SESSION_STORAGE_KEY = 'fms_cross_session'

export interface StorageLike {
  getItem(key: string): string | null
  setItem(key: string, value: string): void
  removeItem(key: string): void
}

export interface CrossTenantSwitchResult {
  accessToken: string
  expiresInSeconds: number
  activeTenantCode: string
  permissions: string[]
}

export interface CrossTenantSession {
  authorizationId: string
  homeTenantCode: string
  activeTenantCode: string
}

/** Pick a route that the short-lived permission projection can actually open. */
export function crossTenantLandingPath(permissions: readonly string[]) {
  if (permissions.includes('voucher:review')) return '/vouchers'
  if (permissions.includes('ledger:balance_view')) return '/ledger-balance'
  if (permissions.includes('ledger:general_view')) return '/ledger-general'
  if (permissions.includes('ledger:detail_view')) return '/ledger-detail'
  if (permissions.includes('audit:view')) return '/audit-logs'
  if (permissions.includes('voucher:view')) return '/vouchers'
  // Approval-only projections do not have a dedicated 1.0 page yet; the
  // notifications page still renders the cross-tenant context and keeps the
  // user inside the authenticated layout.
  return '/notifications'
}

interface AuthSessionSnapshot {
  fms_token: string | null
  fms_refresh_token: string | null
  fms_tenant: string | null
  fms_permissions: string | null
  fms_auth_tenants: string | null
  fms_force_change_password: string | null
}

const AUTH_KEYS: Array<keyof AuthSessionSnapshot> = [
  'fms_token',
  'fms_refresh_token',
  'fms_tenant',
  'fms_permissions',
  'fms_auth_tenants',
  'fms_force_change_password'
]

function currentAuthSession(storage: StorageLike): AuthSessionSnapshot {
  return AUTH_KEYS.reduce((session, key) => {
    session[key] = storage.getItem(key)
    return session
  }, {} as AuthSessionSnapshot)
}

function parseJson<T>(value: string | null): T | null {
  if (!value) return null
  try { return JSON.parse(value) as T } catch { return null }
}

function writeAuthSession(storage: StorageLike, session: AuthSessionSnapshot) {
  for (const key of AUTH_KEYS) {
    const value = session[key]
    if (value === null) storage.removeItem(key)
    else storage.setItem(key, value)
  }
}

function validAuthorizationId(value: unknown): value is string {
  return typeof value === 'string' && /^[1-9][0-9]{0,18}$/.test(value)
    && BigInt(value) <= 9223372036854775807n
}

export function readCrossTenantSession(storage: StorageLike): CrossTenantSession | null {
  const session = parseJson<{ authorizationId: unknown; homeTenantCode: string; activeTenantCode: string }>(storage.getItem(CROSS_SESSION_STORAGE_KEY))
  if (!session || !session.homeTenantCode || !session.activeTenantCode) return null
  const id = typeof session.authorizationId === 'number' && Number.isSafeInteger(session.authorizationId)
    && session.authorizationId > 0 ? String(session.authorizationId) : session.authorizationId
  if (!validAuthorizationId(id)) return null
  return { authorizationId: id, homeTenantCode: session.homeTenantCode, activeTenantCode: session.activeTenantCode }
}

export function isCrossTenantSession(storage: StorageLike): boolean {
  return readCrossTenantSession(storage) !== null
}

/** Save the original authenticated session once; repeated calls never replace it. */
export function saveHomeSession(storage: StorageLike): AuthSessionSnapshot {
  const existing = parseJson<AuthSessionSnapshot>(storage.getItem(HOME_SESSION_STORAGE_KEY))
  if (existing && typeof existing === 'object' && existing.fms_token) return existing

  const snapshot = currentAuthSession(storage)
  if (!snapshot.fms_token || !snapshot.fms_tenant) throw new Error('当前登录会话不存在')
  storage.setItem(HOME_SESSION_STORAGE_KEY, JSON.stringify(snapshot))
  return snapshot
}

/**
 * Atomically from the caller's perspective activate a backend-issued short
 * lived token. Validation happens before touching storage so failed responses
 * cannot discard the home session.
 */
export function activateCrossTenantSession(
  storage: StorageLike,
  result: CrossTenantSwitchResult,
  metadata: { authorizationId: string; homeTenantCode: string }
) {
  if (isCrossTenantSession(storage)) throw new Error('不可在跨企业视图内再次切换企业')
  if (!result?.accessToken || !result.activeTenantCode || !Array.isArray(result.permissions) || !metadata?.homeTenantCode || !validAuthorizationId(metadata.authorizationId)) {
    throw new Error('跨企业切换响应无效')
  }

  const homeSession = saveHomeSession(storage)
  const crossSession: CrossTenantSession = {
    authorizationId: metadata.authorizationId,
    homeTenantCode: metadata.homeTenantCode,
    activeTenantCode: result.activeTenantCode
  }

  storage.setItem('fms_token', result.accessToken)
  // Cross-tenant access tokens are not refreshable.  The home refresh token is
  // retained only inside the protected home-session snapshot.
  storage.removeItem('fms_refresh_token')
  storage.setItem('fms_tenant', result.activeTenantCode)
  storage.setItem('fms_permissions', JSON.stringify(result.permissions))
  storage.setItem(CROSS_SESSION_STORAGE_KEY, JSON.stringify(crossSession))
  return { homeSession, crossSession }
}

/** Restore the original login session and leave no marker that could trigger a nested switch. */
export function restoreHomeSession(storage: StorageLike, verified?: { contextRef: string; menuActions: string[]; expiresAt: string }): boolean {
  const homeSession = parseJson<AuthSessionSnapshot>(storage.getItem(HOME_SESSION_STORAGE_KEY))
  if (!homeSession || typeof homeSession !== 'object' || !homeSession.fms_token || !homeSession.fms_tenant) return false
  if (verified) {
    const cross = readCrossTenantSession(storage)
    if (!cross || cross.homeTenantCode !== homeSession.fms_tenant || cross.activeTenantCode !== storage.getItem('fms_tenant')
      || typeof verified.contextRef !== 'string' || !verified.contextRef || !Array.isArray(verified.menuActions)
      || verified.menuActions.some(action => typeof action !== 'string') || !Number.isFinite(Date.parse(verified.expiresAt))
      || Date.parse(verified.expiresAt) <= Date.now()) return false
    homeSession.fms_token = verified.contextRef
    homeSession.fms_permissions = JSON.stringify(verified.menuActions)
  }
  writeAuthSession(storage, homeSession)
  storage.removeItem(HOME_SESSION_STORAGE_KEY)
  storage.removeItem(CROSS_SESSION_STORAGE_KEY)
  return true
}
