import axios from 'axios'
import { computed, onScopeDispose, reactive, ref, shallowRef, watch } from 'vue'
import {
  getApiErrorMessage,
  listWecomEmployees,
  syncWecomEmployees,
  type WecomEmployee,
  type WecomSyncResult
} from '../api/p1'
import { tenantQueryContext } from './tenant-query-context'

export function useWecomEmployees(
  canSync: () => boolean,
  unavailable: () => string,
  tenantCode: () => string
) {
  const employees = shallowRef<WecomEmployee[]>([])
  const loaded = ref(false)
  const result = shallowRef<WecomSyncResult | null>(null)
  const busy = ref<'read' | 'sync' | null>(null)
  const error = ref('')
  const blocked = ref('')
  const unresolvedTenants = reactive(new Set<string>())
  const unknownResult = computed(() => unresolvedTenants.has(tenantCode()) && busy.value !== 'sync')
  let sequence = 0,
    disposed = false
  const syncDisabledReason = computed(() =>
    unresolvedTenants.has(tenantCode())
      ? busy.value === 'sync'
        ? '正在同步，请等待本次结果。'
        : '同步结果尚未确认，请先核实，勿重复同步。'
      : blocked.value || unavailable()
  )
  const current = (number: number, generation: number) =>
    !disposed &&
    canSync() &&
    !tenantQueryContext.changing &&
    sequence === number &&
    tenantQueryContext.generation === generation

  async function load() {
    if (disposed || !canSync() || tenantQueryContext.changing || busy.value) return
    const number = ++sequence,
      generation = tenantQueryContext.generation
    busy.value = 'read'
    error.value = ''
    employees.value = []
    loaded.value = false
    try {
      const rows = await listWecomEmployees()
      if (current(number, generation)) {
        employees.value = rows
        loaded.value = true
      }
    } catch (failure) {
      if (current(number, generation))
        error.value = getApiErrorMessage(failure, '员工列表读取失败，请重新读取。')
    } finally {
      if (current(number, generation)) busy.value = null
    }
  }

  async function synchronize() {
    if (
      disposed ||
      !canSync() ||
      tenantQueryContext.changing ||
      busy.value ||
      syncDisabledReason.value
    )
      return
    const number = ++sequence,
      generation = tenantQueryContext.generation
    const originTenant = tenantCode()
    unresolvedTenants.add(originTenant)
    busy.value = 'sync'
    error.value = ''
    result.value = null
    try {
      const value = await syncWecomEmployees()
      unresolvedTenants.delete(originTenant)
      if (!current(number, generation)) return
      result.value = value
      try {
        const rows = await listWecomEmployees()
        if (current(number, generation)) {
          employees.value = rows
          loaded.value = true
        }
      } catch (failure) {
        if (current(number, generation)) {
          employees.value = []
          loaded.value = false
          error.value = `同步已完成，员工列表读取失败：${getApiErrorMessage(failure, '请重新读取。')}`
        }
      }
    } catch (failure) {
      const response = axios.isAxiosError(failure) ? failure.response : undefined
      const code: unknown = (response?.data as { code?: unknown } | undefined)?.code
      const notDispatched =
        (code === 1096 && response?.status === 403) || (code === 1097 && response?.status === 503)
      // 原请求的确定结果只解除原企业防重，旧页面的员工及提示仍不得回填。
      if (notDispatched) unresolvedTenants.delete(originTenant)
      if (!current(number, generation)) return
      error.value = notDispatched
        ? getApiErrorMessage(failure, '企微同步暂不可用。')
        : '同步结果尚未确认，请先核实，勿重复同步。'
      if (code === 1096 && response?.status === 403) blocked.value = error.value
    } finally {
      if (current(number, generation)) busy.value = null
    }
  }

  watch(
    [canSync, tenantCode, () => tenantQueryContext.generation, () => tenantQueryContext.changing],
    () => {
      sequence++
      employees.value = []
      loaded.value = false
      result.value = null
      busy.value = null
      error.value = ''
      blocked.value = ''
      const number = sequence
      queueMicrotask(() => {
        if (number === sequence) void load()
      })
    },
    { immediate: true, flush: 'sync' }
  )
  watch(
    unavailable,
    () => {
      blocked.value = ''
    },
    { flush: 'sync' }
  )
  onScopeDispose(() => {
    disposed = true
    sequence++
  })
  return {
    employees,
    loaded,
    result,
    busy,
    error,
    unknownResult,
    syncDisabledReason,
    load,
    synchronize
  }
}
