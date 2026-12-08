import { reactive, readonly } from 'vue'

// 仅作页面请求失效标记；当前身份与本企资格始终由服务端核验。
const state = reactive({ generation: 0, changing: false })
export const tenantQueryContext = readonly(state)

export function beginTenantQueryContextChange() {
  state.changing = true
  return ++state.generation
}

export function finishTenantQueryContextChange(generation: number) {
  if (state.generation !== generation) return
  state.changing = false
  state.generation++
}

export function refreshTenantQueryContext(event?: StorageEvent) {
  // 同一会话换发凭据时继续使用当前请求范围。清空凭据和身份字段变化仍会使旧请求失效。
  if (event?.storageArea === window.localStorage && event.oldValue !== null && event.newValue !== null
    && (event.key === 'fms_token' || event.key === 'fms_refresh_token')) return
  if (!state.changing) state.generation++
}
