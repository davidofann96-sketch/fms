import type { TenantThemeChange } from '../api/p1'

export interface ThemeSession {
  tenantCode: string
  instance: string
  source: string | null
}

const PENDING_THEME_KEY = 'fms_pending_theme_operation'
type PendingThemeOperation = { session: ThemeSession; request: TenantThemeChange }
let pendingInDocument: PendingThemeOperation | null = null

export function sameThemeSession(left: ThemeSession | null, right: ThemeSession | null) {
  return left === right || Boolean(left && right && left.tenantCode === right.tenantCode
    && left.instance === right.instance && left.source === right.source)
}

export function clearPendingThemeOperation() {
  pendingInDocument = null
  try { window.sessionStorage.removeItem(PENDING_THEME_KEY) } catch { /* 不影响退出。 */ }
}

export function rememberPendingThemeOperation(session: ThemeSession, request: TenantThemeChange) {
  pendingInDocument = { session, request }
  try {
    window.sessionStorage.setItem(PENDING_THEME_KEY, JSON.stringify(pendingInDocument))
  } catch { /* 此标签页不可用时仍保留当前文档内的原请求。 */ }
}

export function readPendingThemeOperation(session: ThemeSession): TenantThemeChange | null {
  let pending = pendingInDocument
  if (!pending) {
    try {
      const serialized = window.sessionStorage.getItem(PENDING_THEME_KEY)
      pending = serialized ? JSON.parse(serialized) : null
    } catch { clearPendingThemeOperation() }
  }
  if (!pending) return null
  const { request } = pending
  if (!sameThemeSession(session, pending.session) || !request
    || typeof request.operationId !== 'string' || !/^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(request.operationId)
    || typeof request.expectedRevision !== 'string' || !request.expectedRevision
    || !['BLUE', 'TEAL', 'VIOLET'].includes(request.themeId)) {
    clearPendingThemeOperation()
    return null
  }
  pendingInDocument = pending
  return request
}
