import type { CrossAuthorizationCreatePayload, CrossAuthorizationEditPayload } from '../api/p1'
import { CROSS_SESSION_STORAGE_KEY } from './cross-tenant-session'

const PENDING_EDITS_KEY = 'fms_pending_cross_authorization_edits'

type EditSession = { instance: string; tenantCode: string; source: string | null }

export type PendingCrossAuthorizationEdit = {
  authorizationId: string
  sourceTenantId: string
  targetTenantId: string
  targetLabel: string
  expectedVersion: string
  payload: CrossAuthorizationEditPayload & { requestKey: string }
}

export type PendingCrossAuthorizationCreate = {
  payload: CrossAuthorizationCreatePayload
  targetLabel: string
}

type StoredRequests = {
  session: EditSession
  requests: PendingCrossAuthorizationEdit[]
  create?: PendingCrossAuthorizationCreate | null
}
let inDocument: StoredRequests | null = null

export function currentCrossEditSession(): EditSession | null {
  const storage = window.localStorage
  const instance = storage.getItem('fms_login_instance')
  const tenantCode = storage.getItem('fms_tenant')
  if (!instance || !tenantCode || !storage.getItem('fms_token') || storage.getItem(CROSS_SESSION_STORAGE_KEY) !== null) return null
  return { instance, tenantCode, source: storage.getItem('fms_auth_source') }
}

export function sameCrossEditSession(first: EditSession, second: EditSession | null) {
  return second !== null && first.instance === second.instance && first.tenantCode === second.tenantCode && first.source === second.source
}

export function clearPendingCrossAuthorizationRequests() {
  inDocument = null
  try { window.sessionStorage.removeItem(PENDING_EDITS_KEY) } catch { /* 退出仍清除当前文档内数据。 */ }
}

const validId = (value: unknown): value is string => typeof value === 'string' && /^[1-9][0-9]{0,18}$/.test(value)
  && BigInt(value) <= 9223372036854775807n

function validEdit(request: PendingCrossAuthorizationEdit) {
  const payload = request?.payload
  return validId(request?.authorizationId) && validId(request.sourceTenantId) && validId(request.targetTenantId)
    && typeof request.targetLabel === 'string' && typeof request.expectedVersion === 'string' && !!request.expectedVersion
    && !!payload && validId(payload.expectedRevision) && typeof payload.requestKey === 'string' && /^[0-9a-f]{32}$/.test(payload.requestKey)
    && Array.isArray(payload.permissions) && payload.permissions.length > 0
    && payload.permissions.every(permission => ['QUERY', 'VOUCHER_REVIEW', 'AUDIT'].includes(permission))
    && (payload.permissionSemanticsVersion === undefined || payload.permissionSemanticsVersion === request.expectedVersion)
    && typeof payload.validUntil === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(payload.validUntil)
    && (payload.description === undefined || payload.description === null || typeof payload.description === 'string')
}

function validCreate(request: PendingCrossAuthorizationCreate) {
  const payload = request?.payload
  return typeof request?.targetLabel === 'string' && !!payload && validId(payload.targetTenantId)
    && typeof payload.requestKey === 'string' && /^[0-9a-f]{32}$/.test(payload.requestKey)
    && typeof payload.permissionSemanticsVersion === 'string' && !!payload.permissionSemanticsVersion
    && Array.isArray(payload.permissions) && payload.permissions.length > 0
    && payload.permissions.every(permission => ['QUERY', 'VOUCHER_REVIEW', 'AUDIT'].includes(permission))
    && typeof payload.validFrom === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(payload.validFrom)
    && typeof payload.validUntil === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(payload.validUntil)
    && (payload.description === null || typeof payload.description === 'string')
}

function readStoredRequests(session: EditSession): StoredRequests | null {
  let saved = inDocument
  if (!saved) {
    try {
      const text = window.sessionStorage.getItem(PENDING_EDITS_KEY)
      if (text) saved = JSON.parse(text)
    } catch { clearPendingCrossAuthorizationRequests() }
  }
  if (!saved) return null
  if (!sameCrossEditSession(session, saved.session ?? null)) {
    clearPendingCrossAuthorizationRequests()
    return null
  }
  inDocument = {
    session,
    requests: Array.isArray(saved.requests) ? saved.requests.filter(validEdit) : [],
    create: saved.create != null && validCreate(saved.create) ? saved.create : null
  }
  return inDocument
}

function saveStoredRequests(saved: StoredRequests) {
  if (!sameCrossEditSession(saved.session, currentCrossEditSession())) return
  if (saved.requests.length === 0 && saved.create == null) {
    clearPendingCrossAuthorizationRequests()
    return
  }
  inDocument = saved
  try { window.sessionStorage.setItem(PENDING_EDITS_KEY, JSON.stringify(inDocument)) }
  catch { /* 浏览器无法写入时仍保留当前文档中的原请求。 */ }
}

export function readPendingCrossAuthorizationEdits(session: EditSession) {
  return readStoredRequests(session)?.requests ?? []
}

export function savePendingCrossAuthorizationEdits(session: EditSession, requests: PendingCrossAuthorizationEdit[]) {
  if (!sameCrossEditSession(session, currentCrossEditSession())) return
  saveStoredRequests({ session, requests, create: readStoredRequests(session)?.create })
}

export function readPendingCrossAuthorizationCreate(session: EditSession) {
  return readStoredRequests(session)?.create ?? null
}

export function savePendingCrossAuthorizationCreate(session: EditSession, create: PendingCrossAuthorizationCreate | null) {
  if (!sameCrossEditSession(session, currentCrossEditSession())) return
  saveStoredRequests({ session, create, requests: readStoredRequests(session)?.requests ?? [] })
}
