import { ref, watch } from 'vue'
import type { LedgerAuxiliaryFilter, LedgerPageRequest, LedgerParentSelection, LedgerQueryPage } from '../api/p1'
import { tenantQueryContext } from './tenant-query-context'

export function ledgerAuxiliaryParameters(filters: {
  dimensionCode: string
  dimensionValueCode: string
  auxiliaryTarget: string
}): LedgerAuxiliaryFilter {
  const { dimensionCode, dimensionValueCode, auxiliaryTarget } = filters
  if (!dimensionCode) return {}
  if (auxiliaryTarget?.startsWith('value:')) {
    return { dimensionTypeId: dimensionCode, dimensionValueId: auxiliaryTarget.slice('value:'.length) }
  }
  if (auxiliaryTarget?.startsWith('group:')) {
    return { dimensionTypeId: dimensionCode, dimensionGroupId: auxiliaryTarget.slice('group:'.length) }
  }
  if (dimensionValueCode) return { dimensionCode, dimensionValueCode }
  return { dimensionTypeId: dimensionCode }
}

export function ledgerParentSelection(query: Record<string, unknown>): LedgerParentSelection | null {
  const { parentQuerySnapshotRef, parentQueryDigest, sourceRowKey } = query
  if (typeof parentQuerySnapshotRef !== 'string' || typeof parentQueryDigest !== 'string' || typeof sourceRowKey !== 'string') return null
  return { parentQuerySnapshotRef, parentQueryDigest, sourceRowKey }
}

export function rememberLedgerPage(page: LedgerQueryPage, filters: object) {
  window.history.replaceState({ ...window.history.state, ledger: {
    querySnapshotRef: page.querySnapshotRef, queryDigest: page.queryDigest, pageNo: page.pageNo,
    generation: tenantQueryContext.generation,
    tenant: window.localStorage.getItem('fms_tenant'),
    loginInstance: window.localStorage.getItem('fms_login_instance'),
    filters: JSON.parse(JSON.stringify(filters))
  } }, '')
}

export function restoreLedgerPage(filters: object): LedgerPageRequest | undefined {
  const saved = window.history.state?.ledger
  if (!saved || typeof saved.querySnapshotRef !== 'string' || typeof saved.queryDigest !== 'string'
    || saved.generation !== tenantQueryContext.generation || saved.tenant !== window.localStorage.getItem('fms_tenant')
    || saved.loginInstance !== window.localStorage.getItem('fms_login_instance')
    || !Number.isInteger(saved.pageNo) || saved.pageNo < 1) return undefined
  for (const key of Object.keys(filters)) {
    if (Object.hasOwn(saved.filters || {}, key)) Reflect.set(filters, key, saved.filters[key])
  }
  return { querySnapshotRef: saved.querySnapshotRef, queryDigest: saved.queryDigest, pageNo: saved.pageNo }
}

export function useLedgerQueryPage(clear: () => void) {
  const page = ref<LedgerQueryPage | null>(null)
  let request = 0
  watch(() => tenantQueryContext.generation, () => {
    request++
    page.value = null
    clear()
  })

  function begin(number: number) {
    const current = ++request
    const generation = tenantQueryContext.generation
    const previous = page.value
    if (number === 1) { page.value = null; clear() }
    const params: LedgerPageRequest = number === 1 || !previous ? { pageNo: 1, pageSize: 50 } : {
      querySnapshotRef: previous.querySnapshotRef, queryDigest: previous.queryDigest, pageNo: number, pageSize: previous.pageSize
    }
    return {
      params,
      current: () => current === request && generation === tenantQueryContext.generation && !tenantQueryContext.changing,
      accept(result: LedgerQueryPage) {
        if (current !== request || generation !== tenantQueryContext.generation || tenantQueryContext.changing) return false
        page.value = result
        return true
      },
      reject() {
        if (current === request) { page.value = null; clear() }
      }
    }
  }
  return { page, begin }
}
