<template>
  <p v-if="tenantThemeStyleIssue" class="tenant-theme-style-notice" role="alert">
    {{ tenantThemeStyleIssue === 'BASE_UNAVAILABLE' ? '界面基础样式加载失败。' : '企业主题样式暂不可用，当前使用标准蓝。' }}
  </p>
  <RouterView />
</template>

<script setup lang="ts">
import { onMounted, onUnmounted } from 'vue'
import { START_LOCATION, useRouter } from 'vue-router'
import { initializeTenantThemeStyles, tenantThemeStyleIssue } from './utils/tenant-theme'

const router = useRouter()

function onSharedSessionChange(event: StorageEvent) {
  const storage = window.localStorage
  if (event.storageArea !== storage) return
  const instanceRemoved = event.key === 'fms_login_instance' && event.oldValue !== null && event.newValue === null
  if (event.key !== null && !instanceRemoved) return
  // 旧退出事件到达前可能已建立新会话，以当前共享状态为准。
  if (storage.getItem('fms_login_instance') !== null || storage.getItem('fms_token') !== null) return

  const currentRoute = router.currentRoute.value
  if (currentRoute === START_LOCATION) {
    // 首导航尚未提交，重新进入实际地址以中止旧身份请求，并沿原守卫保留受支持的登录参数。
    const initialRoute = router.resolve(router.options.history.location)
    if (initialRoute.meta.requiresAuth) void router.replace(initialRoute.fullPath)
  } else if (currentRoute.meta.requiresAuth) {
    void router.replace('/login')
  }
}

onMounted(() => {
  initializeTenantThemeStyles()
  window.addEventListener('storage', onSharedSessionChange)
})
onUnmounted(() => window.removeEventListener('storage', onSharedSessionChange))
</script>
