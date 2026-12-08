import { isAxiosError } from 'axios'
import { ref, watch } from 'vue'
import { getTenantTheme, type TenantThemeAppearance } from '../api/p1'
import { readCrossTenantSession, type CrossTenantSession } from './cross-tenant-session'
import { tenantQueryContext } from './tenant-query-context'

let appearance: { instance: string | null; tenantCode: string; theme: TenantThemeAppearance } | undefined
let requestSequence = 0

const THEME_DEFINITION_VERSION = 'THEME_SET_1'
const CROSS_THEME_KEY = 'fms_cross_theme'
const PRIMARY_VARIABLES = [
  '--el-color-primary', '--el-color-primary-rgb', '--el-color-primary-light-3',
  '--el-color-primary-dark-2', '--el-color-primary-light-9'
]
const THEME_PRIMARY_VALUES = {
  BLUE: ['#1d4ed8', '29,78,216', '#1e40af', '#1e3a8a', '#eff6ff'],
  TEAL: ['#0f766e', '15,118,110', '#115e59', '#134e4a', '#f0fdfa'],
  VIOLET: ['#6d28d9', '109,40,217', '#5b21b6', '#4c1d95', '#f5f3ff']
}

export const tenantThemeStyleIssue = ref<'BASE_UNAVAILABLE' | 'DIFFERENCES_UNAVAILABLE' | null>(null)

function hasThemeStyles(root: HTMLElement, themeId: TenantThemeAppearance['themeId']) {
  const style = window.getComputedStyle(root)
  const frameworkWhite = style.getPropertyValue('--el-color-white').trim().toLowerCase()
  return style.getPropertyValue('--fms-theme-base-version').trim() === THEME_DEFINITION_VERSION
    && (frameworkWhite === '#fff' || frameworkWhite === '#ffffff')
    && PRIMARY_VARIABLES.every((property, index) =>
      style.getPropertyValue(property).replace(/\s+/g, '').toLowerCase() === THEME_PRIMARY_VALUES[themeId][index])
}

function renderTheme(themeId: TenantThemeAppearance['themeId']) {
  const root = document.documentElement
  if (themeId !== 'BLUE') {
    root.setAttribute('data-tenant-theme', themeId)
    if (hasThemeStyles(root, themeId)) {
      tenantThemeStyleIssue.value = null
      return
    }
  }

  root.removeAttribute('data-tenant-theme')
  if (!hasThemeStyles(root, 'BLUE')) tenantThemeStyleIssue.value = 'BASE_UNAVAILABLE'
  else tenantThemeStyleIssue.value = themeId === 'BLUE' ? null : 'DIFFERENCES_UNAVAILABLE'
}

export function initializeTenantThemeStyles() {
  renderTheme(appearance?.theme.themeId ?? 'BLUE')
}

export function clearTenantTheme() {
  requestSequence++
  appearance = undefined
  clearCrossThemeSnapshot()
  renderTheme('BLUE')
}

function clearCrossThemeSnapshot() {
  try { window.sessionStorage.removeItem(CROSS_THEME_KEY) } catch { /* 外观缓存可用性不影响业务会话。 */ }
}

function isThemeId(value: unknown): value is TenantThemeAppearance['themeId'] {
  return value === 'BLUE' || value === 'TEAL' || value === 'VIOLET'
}

/** 保留本次切换发起前已核验的外观，仅在切换成功后交给新页面。 */
export function captureCrossTenantTheme() {
  const original = appearance
  return () => {
    clearCrossThemeSnapshot()
    const storage = window.localStorage
    const cross = readCrossTenantSession(storage)
    const instance = storage.getItem('fms_login_instance')
    if (!cross || !instance || !original || original.instance !== instance
      || original.tenantCode !== cross.homeTenantCode || cross.activeTenantCode !== storage.getItem('fms_tenant')) return
    const { themeId, revision, definitionVersion } = original.theme
    try {
      window.sessionStorage.setItem(CROSS_THEME_KEY, JSON.stringify({
        ...cross, instance, themeId, revision, definitionVersion
      }))
    } catch { /* 无可用快照时由跨企页面使用标准蓝。 */ }
  }
}

/** 路由守卫确认当前跨企会话后应用同次切换带入的外观。 */
export function applyCrossTenantTheme(cross: CrossTenantSession, instance: string | null) {
  requestSequence++
  appearance = undefined
  try {
    const serialized = window.sessionStorage.getItem(CROSS_THEME_KEY)
    const snapshot = serialized ? JSON.parse(serialized) : null
    if (instance && snapshot?.instance === instance && snapshot.authorizationId === cross.authorizationId
      && snapshot.homeTenantCode === cross.homeTenantCode && snapshot.activeTenantCode === cross.activeTenantCode
      && snapshot.definitionVersion === THEME_DEFINITION_VERSION && typeof snapshot.revision === 'string'
      && snapshot.revision.length > 0 && isThemeId(snapshot.themeId)) {
      renderTheme(snapshot.themeId)
      return
    }
  } catch { /* 数据缺失或不符合约定时按标准蓝显示。 */ }
  clearCrossThemeSnapshot()
  renderTheme('BLUE')
}

watch(() => tenantQueryContext.changing, changing => {
  if (changing) clearTenantTheme()
}, { flush: 'sync' })

export async function refreshTenantTheme(tenantCode: string, instance: string | null,
    isCurrent: () => boolean, signal?: AbortSignal) {
  if (!isCurrent()) return
  clearCrossThemeSnapshot()
  if (appearance && (appearance.tenantCode !== tenantCode || appearance.instance !== instance)) clearTenantTheme()
  const sequence = ++requestSequence
  const stillCurrent = () => sequence === requestSequence && !signal?.aborted && isCurrent()
  try {
    const theme = await getTenantTheme(tenantCode, signal)
    if (!stillCurrent()) return
    const usable = theme?.definitionVersion === THEME_DEFINITION_VERSION && typeof theme.revision === 'string' && theme.revision.length > 0
      && !theme.fallbackReason && isThemeId(theme.themeId)
    appearance = usable ? { instance, tenantCode, theme } : undefined
    renderTheme(appearance?.theme.themeId ?? 'BLUE')
  } catch (error) {
    if (!stillCurrent()) return
    const status = isAxiosError(error) ? error.response?.status : undefined
    if (status === 401 || status === 403) {
      clearTenantTheme()
      throw error
    }
    renderTheme(appearance?.theme.themeId ?? 'BLUE')
  }
}
