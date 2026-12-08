import type { RouteLocationRaw } from 'vue-router'

type QueryLike = Record<string, unknown>

export function noticeTargetLocation(target: { type: string; ref: string | null } | null,
  tenantCode: string | null): RouteLocationRaw | null {
  if (!target) return null
  switch (target.type) {
    case 'voucher': {
      const id = target.ref
      if (id == null || !/^[1-9][0-9]{0,18}$/.test(id) || BigInt(id) > 9223372036854775807n) return null
      return { name: 'vouchers', query: { voucherId: id } }
    }
    case 'closing': {
      const id = target.ref
      if (!tenantCode || !id?.startsWith(`${tenantCode}-`)) return null
      const period = /^(20[0-9]{2}|2100)-(0?[1-9]|1[0-2])$/.exec(id.slice(tenantCode.length + 1))
      return period ? { path: '/period', query: { year: period[1], month: period[2], periodId: id } } : null
    }
    case 'depreciation': return { path: '/asset-depreciation' }
    case 'cross_auth': return { path: '/cross-authorizations' }
    case 'tenant_initialization': return { path: '/enterprise-info' }
    case 'profile': return { path: '/change-password' }
    default: return null
  }
}

function scalar(query: QueryLike, key: string) {
  const value = query[key]
  return Array.isArray(value) ? String(value[0] ?? '') : String(value ?? '')
}

function integer(query: QueryLike, key: string, minimum: number, maximum: number) {
  const value = Number(scalar(query, key))
  return Number.isInteger(value) && value >= minimum && value <= maximum ? value : null
}

export function noticePeriodTarget(query: QueryLike, fallbackYear: number) {
  return {
    year: integer(query, 'year', 1, 9999) ?? fallbackYear,
    month: integer(query, 'month', 1, 12)
  }
}

export function noticeAssetTarget(query: QueryLike) {
  const status = scalar(query, 'status')
  return {
    status: ['IN_USE', 'IDLE', 'MAINTENANCE'].includes(status) ? status : '',
    fullyDepreciated: scalar(query, 'fullyDepreciated') === 'true'
  }
}

export function noticeReportTarget(query: QueryLike, fallbackYear: number, allowedStatuses: string[]) {
  const month = integer(query, 'month', 1, 12)
  const status = scalar(query, 'status')
  return {
    year: integer(query, 'year', 2000, 2100) ?? fallbackYear,
    months: month == null ? [] : [month],
    statuses: allowedStatuses.includes(status) ? [status] : [...allowedStatuses]
  }
}
