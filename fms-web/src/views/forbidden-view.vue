<template>
  <main class="center-page">
    <h1>{{ sessionUnavailable ? '会话暂不可核对' : '403' }}</h1>
    <p role="alert">{{ sessionUnavailable ? '暂时无法确认当前身份和权限，请重试。' : '无权访问当前页面。' }}</p>
    <p v-if="returnError" role="alert">{{ returnError }}</p>
    <div class="forbidden-actions">
      <el-button :disabled="returning" @click="goBack">返回上一级</el-button>
      <el-button :disabled="returning" :type="canReturnHome ? 'default' : 'primary'" @click="goHome">{{ sessionUnavailable ? '重新检查会话' : '返回主页' }}</el-button>
      <el-button v-if="canReturnHome" type="primary" :loading="returning" @click="returnHome">返回本企业</el-button>
    </div>
  </main>
</template>

<script setup lang="ts">
import { computed, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getApiErrorMessage, returnCrossAuthorizationHome } from '../api/p1'
import { authenticatedLandingPath } from '../router/navigation'
import { CROSS_SESSION_STORAGE_KEY, isCrossTenantSession, restoreHomeSession } from '../utils/cross-tenant-session'
import { beginTenantQueryContextChange, finishTenantQueryContextChange, tenantQueryContext } from '../utils/tenant-query-context'

const router = useRouter()
const route = useRoute()
const sessionUnavailable = computed(() => route.query.reason === 'session')
const storage = window.localStorage
const returning = ref(false)
const returnError = ref('')
const canReturnHome = computed(() => returning.value || (!tenantQueryContext.changing && isCrossTenantSession(storage)))
let mounted = true
onUnmounted(() => { mounted = false })

async function returnHome() {
  if (returning.value || tenantQueryContext.changing || !isCrossTenantSession(storage)) return
  const crossReference = storage.getItem(CROSS_SESSION_STORAGE_KEY)
  const instance = storage.getItem('fms_login_instance')
  const source = storage.getItem('fms_auth_source')
  const tenant = storage.getItem('fms_tenant')
  const token = storage.getItem('fms_token')
  if (!instance || !tenant || !token) return
  returning.value = true
  returnError.value = ''
  const operation = beginTenantQueryContextChange()
  const current = () => mounted && operation === tenantQueryContext.generation
    && crossReference === storage.getItem(CROSS_SESSION_STORAGE_KEY)
    && instance === storage.getItem('fms_login_instance') && source === storage.getItem('fms_auth_source')
    && tenant === storage.getItem('fms_tenant') && token === storage.getItem('fms_token')
  let landing: string | undefined
  try {
    const result = await returnCrossAuthorizationHome()
    if (!current()) return
    if (!result || !restoreHomeSession(storage, result)) {
      returnError.value = '本企业会话不可用，请重新登录'
      return
    }
    landing = authenticatedLandingPath(result.menuActions)
  } catch (error) {
    if (current()) returnError.value = getApiErrorMessage(error, '返回本企业失败')
  } finally {
    finishTenantQueryContextChange(operation)
    returning.value = false
  }
  if (mounted && landing) await router.replace(landing).catch(() => {
    if (mounted) returnError.value = '已返回本企业，请重新进入主页'
  })
}

function storedPermissions() {
  try {
    const permissions = JSON.parse(window.localStorage.getItem('fms_permissions') || '[]') as unknown
    return Array.isArray(permissions)
      ? permissions.filter((permission): permission is string => typeof permission === 'string')
      : []
  } catch {
    return []
  }
}

function goBack() {
  if (window.history.length > 1) {
    router.back()
    return
  }
  goHome()
}

function goHome() {
  if (sessionUnavailable.value) {
    router.replace('/')
    return
  }
  router.replace(authenticatedLandingPath(storedPermissions()))
}
</script>

<style scoped>
.forbidden-actions {
  display: flex;
  gap: 12px;
  margin-top: 20px;
}
</style>
