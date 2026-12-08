<template>
  <el-container class="app-shell">
    <el-aside v-if="shellReady" width="240px" class="side-nav shell-session-content">
      <div ref="shellFocus" class="nav-title" tabindex="-1">FMS</div>
      <el-menu :default-active="activePath" router>
        <template v-for="section in visibleMenuSections" :key="section.index">
          <el-sub-menu v-if="section.children?.length" :index="section.index">
            <template #title>{{ section.label }}</template>
            <el-menu-item
              v-for="item in section.children"
              :key="item.index"
              :index="item.index"
              :disabled="item.disabled"
            >
              {{ item.label }}
            </el-menu-item>
          </el-sub-menu>
          <el-menu-item v-else :index="section.index" :disabled="section.disabled">{{ section.label }}</el-menu-item>
        </template>
      </el-menu>
    </el-aside>
    <el-container v-if="shellReady" class="shell-session-content">
      <el-header class="top-bar">
        <div v-if="crossSession" class="cross-tenant-context" aria-label="跨企业视图">
          <span>当前企业：{{ tenantName }}</span>
          <el-tag type="warning">跨企业视图</el-tag>
          <small>来源企业：{{ tenantLabel(crossSession.homeTenantCode) }}</small>
          <el-button link type="primary" @click="returnHome">返回本企业</el-button>
        </div>
        <el-dropdown v-else-if="hasSwitchTargets" class="tenant-switcher" trigger="click" @command="switchTenant">
          <el-button aria-label="企业切换">企业：{{ tenantName }}<span class="switch-caret">⌄</span></el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item disabled>本企业：{{ tenantName }}</el-dropdown-item>
              <el-dropdown-item v-for="row in switchCandidates" :key="row.authorizationId ?? row.targetTenantId" :command="row.authorizationId">
                {{ row.targetName }}（{{ row.targetCode }}） · {{ crossPermissionLabels(row) }}
              </el-dropdown-item>
              <div class="tenant-switcher-pages">
                <el-button :disabled="switchTargetLoading || switchTargetPage <= 1" @click.stop="loadSwitchTargets(switchTargetPage - 1)">上一页</el-button>
                <span>第 {{ switchTargetPage }} 页 / 共 {{ switchTargetTotal }} 项</span>
                <el-button :disabled="switchTargetLoading || !switchTargetHasNext" @click.stop="loadSwitchTargets(switchTargetPage + 1)">下一页</el-button>
              </div>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <span v-else>企业：{{ tenantName }}</span>
        <div class="top-bar-actions" aria-label="页面操作">
          <el-popover placement="bottom-end" :width="360" trigger="click" @show="loadNotices">
            <template #reference><el-badge :value="noticeSummary?.unreadCount ?? ''" :hidden="!noticeSummary || noticeSummary.unreadCount === '0'" class="notice-badge"><el-button circle aria-label="未读通知">通知</el-button></el-badge></template>
            <div class="notice-popover">
              <strong>未读通知</strong>
              <p v-if="noticeSummaryFailed" role="status">暂时无法读取通知</p>
              <p v-else-if="!noticeSummary" role="status">正在读取通知</p>
              <el-empty v-else-if="noticeSummary.latest.length === 0" description="暂无未读通知" :image-size="52" />
              <el-button v-for="notice in noticeSummary?.latest" :key="notice.noticeId" link type="primary" :title="notice.occurredAt ?? undefined" @click="activeNoticeId = notice.noticeId">{{ notice.title || '查看通知' }}</el-button>
              <el-button link type="primary" @click="router.push('/notifications')">查看全部</el-button>
            </div>
          </el-popover>
          <el-button v-if="!crossSession" @click="router.push('/change-password')">账号安全</el-button>
          <el-button @click="logout">退出</el-button>
        </div>
      </el-header>
      <el-main>
        <RouterView />
      </el-main>
      <NoticeDetailDialog v-if="activeNoticeId" :key="activeNoticeId" :notice-id="activeNoticeId" @close="activeNoticeId = null" @read="loadNotices" />
    </el-container>
    <main v-else ref="transitionFocus" class="shell-transition" tabindex="-1" aria-labelledby="shell-transition-title">
      <h1 id="shell-transition-title" aria-live="polite">{{ transitionMessage }}</h1>
      <a v-if="transitionTarget" :href="transitionTarget">{{ transitionTarget === '/login' ? '前往登录' : '继续进入' }}</a>
      <el-button v-else-if="transitionKind === 'switch' || transitionKind === 'return'" @click="logout">退出</el-button>
    </main>
  </el-container>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { isAxiosError } from 'axios'
import { ElMessage } from 'element-plus'
import { appMenuSections, authenticatedLandingPath, crossVoucherReviewPermissions, withEnterpriseInformationMenu } from '../router/navigation'
import { beginTenantQueryContextChange, finishTenantQueryContextChange, refreshTenantQueryContext, tenantQueryContext } from '../utils/tenant-query-context'
import { captureCrossTenantTheme, clearTenantTheme, refreshTenantTheme } from '../utils/tenant-theme'
import { clearAuthStorage, getTenantSelfSummaryAccess, getCurrentUser, getApiErrorMessage, getNoticeUnreadSummary, listCrossSwitchTargets, switchCrossAuthorizationTenant, returnCrossAuthorizationHome, type CrossSwitchTarget, type NoticeUnreadSummary, logoutPasswordSession, recordPasswordActivity, recordWecomActivity } from '../api/p1'
import { CROSS_SESSION_STORAGE_KEY, crossTenantLandingPath, isCrossTenantSession, readCrossTenantSession, restoreHomeSession } from '../utils/cross-tenant-session'
import NoticeDetailDialog from './notice-detail-dialog.vue'

const router = useRouter()
const route = useRoute()
const storage = window.localStorage
const shellFocus = ref<HTMLElement>()
const transitionFocus = ref<HTMLElement>()
const transitionKind = ref<'switch' | 'return' | 'logout' | 'session'>('session')
const transitionTarget = ref<string | null>(null)
let shellOperation: number | undefined

function readShellSession() {
  return {
    instance: storage.getItem('fms_login_instance'),
    source: storage.getItem('fms_auth_source'),
    tenantCode: storage.getItem('fms_tenant'),
    crossReference: storage.getItem(CROSS_SESSION_STORAGE_KEY),
    signedIn: Boolean(storage.getItem('fms_token'))
  }
}

const initialSession = readShellSession()
const shellSession = computed(() => ({
  generation: tenantQueryContext.generation,
  ...readShellSession()
}))

function sameShellSession(expected: ReturnType<typeof readShellSession>, current = readShellSession()) {
  return expected.instance === current.instance && expected.source === current.source
    && expected.tenantCode === current.tenantCode && expected.crossReference === current.crossReference
    && expected.signedIn === current.signedIn
}

const shellReady = computed(() => !tenantQueryContext.changing && shellSession.value.signedIn
  && Boolean(shellSession.value.tenantCode) && sameShellSession(initialSession, shellSession.value))

const transitionMessage = computed(() => {
  if (transitionKind.value === 'switch') return '正在切换企业'
  if (transitionKind.value === 'return') return '正在返回本企业'
  if (transitionKind.value === 'logout') return '正在退出登录'
  return '正在确认当前登录会话'
})

watch(shellReady, ready => {
  (ready ? shellFocus.value : transitionFocus.value)?.focus({ preventScroll: true })
}, { flush: 'post' })
watch([transitionKind, transitionTarget], () => {
  if (!shellReady.value) transitionFocus.value?.focus({ preventScroll: true })
}, { flush: 'post' })

const noticeSummary = ref<NoticeUnreadSummary | null>(null)
const noticeSummaryFailed = ref(false)
const activeNoticeId = ref<string | null>(null)
const switchTargets = ref<CrossSwitchTarget[]>([])
const switchTargetPage = ref(1)
const switchTargetPageSize = 20
const switchTargetTotal = ref('0')
const switchTargetLoading = ref(false)
const switchTargetHasNext = computed(() => BigInt(switchTargetPage.value) * BigInt(switchTargetPageSize) < BigInt(switchTargetTotal.value))
const hasSwitchTargets = computed(() => BigInt(switchTargetTotal.value) > 1n)
let switchTargetSequence = 0
const NOTICE_POLL_INTERVAL_MS = 30_000
let noticePollTimer: number | undefined
let noticePollGeneration: number | undefined
const enterpriseInformationAvailable = ref(false)
let enterpriseSequence = 0
let enterpriseController: AbortController | undefined
let enterpriseMounted = true

function currentShellScope(generation: number) {
  return enterpriseMounted && generation === tenantQueryContext.generation
    && shellReady.value && sameShellSession(initialSession)
}

function clearEnterpriseInformationAccess() {
  enterpriseSequence++
  enterpriseController?.abort()
  enterpriseController = undefined
  enterpriseInformationAvailable.value = false
}
async function refreshEnterpriseInformationAccess() {
  clearEnterpriseInformationAccess()
  const generation = tenantQueryContext.generation
  if (!currentShellScope(generation) || shellSession.value.tenantCode === 'system') return
  const sequence = enterpriseSequence
  enterpriseController = new AbortController()
  try {
    const result = await getTenantSelfSummaryAccess(enterpriseController.signal)
    if (sequence === enterpriseSequence && currentShellScope(generation)) {
      enterpriseInformationAvailable.value = result.available === true
    }
  } catch { /* 资格请求失败时保持隐藏，不能回用旧资格。 */ }
}

async function refreshThemeOnFocus() {
  const generation = tenantQueryContext.generation
  const session = readShellSession()
  const { tenantCode } = session
  const current = () => currentShellScope(generation) && sameShellSession(session)
  if (!tenantCode || tenantCode === 'system' || session.crossReference || !current()) return
  try {
    const me = await getCurrentUser()
    if (!current()) return
    if (me?.user?.tenantCode !== tenantCode) {
      clearTenantTheme()
      void router.replace({ path: '/403', query: { reason: 'session' } })
      return
    }
    await refreshTenantTheme(tenantCode, session.instance, current)
  } catch (error) {
    if (!current()) return
    const status = isAxiosError(error) ? error.response?.status : undefined
    if (status === 401 || status === 403) {
      clearTenantTheme()
      void router.replace(status === 401 ? '/login' : '/403')
    }
  }
}
watch(() => tenantQueryContext.generation, () => { void refreshEnterpriseInformationAccess() }, { flush: 'sync' })
watch(() => tenantQueryContext.generation, () => {
  switchTargetSequence++
  switchTargets.value = []
  switchTargetPage.value = 1
  switchTargetTotal.value = '0'
  switchTargetLoading.value = false
  noticeSummary.value = null
  noticeSummaryFailed.value = false
  activeNoticeId.value = null
  if (shellReady.value) {
    void loadSwitchTargets()
    void loadNotices()
  }
}, { flush: 'sync' })
watch(() => route.fullPath, () => { void refreshEnterpriseInformationAccess() })

const activePath = computed(() => route.path)
const crossSession = computed(() => shellSession.value.crossReference ? readCrossTenantSession(storage) : null)
const menuPermissions = computed(() => {
  if (!shellSession.value.signedIn) return new Set<string>()
  try {
    const codes: unknown = JSON.parse(storage.getItem('fms_permissions') || '[]')
    return new Set<string>(Array.isArray(codes) ? codes.filter(code => typeof code === 'string') : [])
  } catch {
    return new Set<string>()
  }
})
const visibleMenuSections = computed(() => {
  const permits = (permissions?: readonly string[]) => !permissions?.length
    || permissions.some(permission => menuPermissions.value.has(permission))
  const sections = appMenuSections.filter(section => permits(section.permissions)).map(section => ({
    ...section,
    children: section.children?.filter(item => permits(item.index === '/vouchers' && crossSession.value
      ? crossVoucherReviewPermissions : item.permissions))
  }))
  return withEnterpriseInformationMenu(sections, enterpriseInformationAvailable.value)
    .filter(section => !section.children || section.children.length > 0)
})
const tenantCode = computed(() => shellSession.value.tenantCode || '未选择')
const knownTenants = computed(() => {
  if (!shellSession.value.signedIn) return []
  try {
    const tenants: unknown = JSON.parse(storage.getItem('fms_auth_tenants') || '[]')
    return Array.isArray(tenants) ? tenants as Array<{ tenantCode: string; tenantName: string }> : []
  } catch {
    return []
  }
})
const tenantName = computed(() => tenantLabel(tenantCode.value))
const switchCandidates = computed(() => switchTargets.value.filter(row => row.authorizationId !== null && row.targetCode !== tenantCode.value))
const tenantLabel = (code: string) => knownTenants.value.find(item => item?.tenantCode === code)?.tenantName || code
const crossPermissionLabels = (row: CrossSwitchTarget) => {
  const labels: Record<string, string> = { QUERY: '查询', VOUCHER_REVIEW: '复核', AUDIT: '审计' }
  return row.permissions.map((permission) => labels[permission] || permission).join('、') || '无'
}

function beginShellTransition(kind: typeof transitionKind.value) {
  transitionKind.value = kind
  transitionTarget.value = null
  const operation = beginTenantQueryContextChange()
  shellOperation = operation
  return operation
}

function ownsShellTransition(operation: number) {
  return enterpriseMounted && shellOperation === operation && tenantQueryContext.generation === operation
}

function navigateFromTransition(operation: number, target: string) {
  if (!ownsShellTransition(operation)) return
  transitionTarget.value = target
  // 新页面经原路由守卫进入。跳转到达前旧页面保持卸载。
  try { window.location.assign(target) } catch { /* 保留可用的继续进入链接。 */ }
}

function navigateForCurrentSession(operation: number) {
  navigateFromTransition(operation, readShellSession().signedIn ? window.location.href : '/login')
}

function finishOrRecheckTransition(operation: number, original: ReturnType<typeof readShellSession>) {
  if (!ownsShellTransition(operation)) return
  if (!sameShellSession(original)) {
    navigateForCurrentSession(operation)
    return
  }
  shellOperation = undefined
  finishTenantQueryContextChange(operation)
}

function onShellStorageChange(event: StorageEvent) {
  if (event.storageArea !== storage) return
  if (!enterpriseMounted || tenantQueryContext.changing) return
  if (!sameShellSession(initialSession)) {
    navigateForCurrentSession(beginShellTransition('session'))
    return
  }
  refreshTenantQueryContext(event)
}

function concealCachedShell() {
  const shell = (shellFocus.value ?? transitionFocus.value)?.closest('.app-shell')
  shell?.classList.add('shell-cache-suspended')
}

function onShellPageHide(event: PageTransitionEvent) {
  if (event.persisted) concealCachedShell()
}

function onShellPageShow(event: PageTransitionEvent) {
  if (!event.persisted) return
  // 本地仍是同一会话也可能已撤权。先隐藏旧 DOM，再让新文档通过路由守卫核当前授权。
  concealCachedShell()
  const operation = beginShellTransition('session')
  if (!readShellSession().signedIn) {
    navigateFromTransition(operation, '/login')
    return
  }
  transitionTarget.value = window.location.href
  try { window.location.reload() } catch { /* 保留继续进入链接。 */ }
}

async function logout() {
  const mayLeaveSwitch = (transitionKind.value === 'switch' || transitionKind.value === 'return') && !transitionTarget.value
  if (!enterpriseMounted || (tenantQueryContext.changing && !mayLeaveSwitch)) return
  const original = readShellSession()
  if (!sameShellSession(initialSession, original)) {
    navigateForCurrentSession(beginShellTransition('session'))
    return
  }
  const operation = beginShellTransition('logout')
  const passwordSession = original.source === 'password-session'
  const homeAvailable = !passwordSession || original.crossReference === null
    || (isCrossTenantSession(storage) && restoreHomeSession(storage))
  const logoutSession = readShellSession()
  let logoutUnconfirmed = false
  if (passwordSession) {
    try {
      if (!homeAvailable) throw new Error('原会话不可用')
      await logoutPasswordSession()
    }
    catch { logoutUnconfirmed = true }
  }
  if (!ownsShellTransition(operation)) return
  if (!sameShellSession(logoutSession)) {
    navigateForCurrentSession(operation)
    return
  }
  stopNoticePolling()
  clearAuthStorage()
  const signedOutSession = readShellSession()
  if (logoutUnconfirmed) ElMessage.warning('服务端退出结果未确认，本设备登录信息已清除')
  transitionTarget.value = '/login'
  try {
    await router.push('/login')
    if (router.currentRoute.value.path === '/login') return
  } catch { /* 使用同一登录入口重新导航。 */ }
  if (sameShellSession(signedOutSession)) navigateFromTransition(operation, '/login')
  else navigateForCurrentSession(operation)
}

let activityTimer: number | undefined
let idleTimer: number | undefined
let latestServerTime = 0
let readingPasswordIdle = false
let wecomActivityEligible = false
let wecomUnavailableNotified = false
const activityInstance = window.localStorage.getItem('fms_login_instance')

function refreshPasswordIdle() {
  const storage = window.localStorage
  const generation = tenantQueryContext.generation
  if (readingPasswordIdle || !currentShellScope(generation) || !activityInstance
    || storage.getItem('fms_login_instance') !== activityInstance
    || storage.getItem('fms_auth_source') !== 'password-session' || storage.getItem('fms_tenant') === 'system') return
  readingPasswordIdle = true
  void getCurrentUser().then(result => {
    if (currentShellScope(generation) && result.passwordSession) scheduleIdle(result.passwordSession)
  }).catch(() => { /* 会话失效由认证响应处理，查询故障不触发退出。 */ })
    .finally(() => { readingPasswordIdle = false })
}

function onSessionPageVisible() {
  // 后台页面的计时可能暂停，恢复可见时仅重读原设备状态。
  if (document.visibilityState === 'visible') refreshPasswordIdle()
}

function scheduleIdle(projection: { serverTime: string; idleExpiresAt: string | null }) {
  if (!enterpriseMounted || !activityInstance || window.localStorage.getItem('fms_login_instance') !== activityInstance) return
  const server = Date.parse(projection.serverTime)
  const deadline = projection.idleExpiresAt === null ? null : Date.parse(projection.idleExpiresAt)
  if (!Number.isFinite(server) || server < latestServerTime || (deadline !== null && !Number.isFinite(deadline))) return
  latestServerTime = server
  if (idleTimer !== undefined) window.clearTimeout(idleTimer)
  idleTimer = undefined
  if (deadline !== null) {
    idleTimer = window.setTimeout(() => {
      idleTimer = undefined
      if (!enterpriseMounted || !sameShellSession(initialSession)
        || window.localStorage.getItem('fms_login_instance') !== activityInstance) return
      if (window.localStorage.getItem('fms_auth_source') === 'password-session') {
        // 同一设备的其他标签页可能已更新服务端活动时间。
        refreshPasswordIdle()
        return
      }
      ElMessage.warning('长时间未操作，已自动退出')
      void logout()
    }, Math.max(0, deadline - server))
  }
}
function onActualActivity(event: Event) {
  const storage = window.localStorage
  const source = storage.getItem('fms_auth_source')
  const tenant = storage.getItem('fms_tenant')
  if (!event.isTrusted || !activityInstance || storage.getItem('fms_login_instance') !== activityInstance
    || document.visibilityState !== 'visible' || tenantQueryContext.changing || !tenant || tenant === 'system'
    || (source !== 'password-session' && !(source === 'wecom' && wecomActivityEligible))
    || activityTimer !== undefined) return
  const generation = tenantQueryContext.generation
  const crossSessionRef = storage.getItem(CROSS_SESSION_STORAGE_KEY)
  // 合并前台操作时保留实际操作发生的会话与企业范围。
  const isOriginalScope = () => enterpriseMounted && generation === tenantQueryContext.generation
    && !tenantQueryContext.changing && storage.getItem('fms_login_instance') === activityInstance
    && storage.getItem('fms_auth_source') === source && storage.getItem('fms_tenant') === tenant
    && storage.getItem(CROSS_SESSION_STORAGE_KEY) === crossSessionRef
  activityTimer = window.setTimeout(() => {
    activityTimer = undefined
    if (!isOriginalScope() || document.visibilityState !== 'visible') return
    const record = source === 'wecom' ? recordWecomActivity : recordPasswordActivity
    void record().then(result => {
      if (!isOriginalScope()) return
      wecomUnavailableNotified = false
      scheduleIdle(result)
    }).catch(error => {
      if (isOriginalScope() && source === 'wecom' && !wecomUnavailableNotified
        && getApiErrorMessage(error, '') === '会话状态暂不可核') {
        wecomUnavailableNotified = true
        ElMessage.warning('会话状态暂不可核')
      }
    })
  }, 1000)
}
const activityEvents = ['pointermove', 'pointerdown', 'keydown', 'touchstart', 'wheel'] as const
async function loadSwitchTargets(page = 1) {
  const generation = tenantQueryContext.generation
  if (!currentShellScope(generation) || shellSession.value.tenantCode === 'system' || isCrossTenantSession(storage)) return
  const sequence = ++switchTargetSequence
  switchTargetLoading.value = true
  try {
    const result = await listCrossSwitchTargets(page, switchTargetPageSize)
    if (sequence !== switchTargetSequence || !currentShellScope(generation)) return
    switchTargets.value = result.records
    switchTargetPage.value = result.page
    switchTargetTotal.value = result.total
  } catch (error) {
    if (sequence === switchTargetSequence && currentShellScope(generation)) {
      switchTargets.value = []
      switchTargetTotal.value = '0'
      ElMessage.error(getApiErrorMessage(error, '企业切换目标加载失败'))
    }
  } finally {
    if (sequence === switchTargetSequence) switchTargetLoading.value = false
  }
}
async function switchTenant(authorizationId: string) {
  const row = switchCandidates.value.find((item) => item.authorizationId === authorizationId)
  const original = readShellSession()
  if (!row || original.crossReference || !shellReady.value || !sameShellSession(initialSession, original)) return
  const keepTheme = captureCrossTenantTheme()
  const operation = beginShellTransition('switch')
  try {
    const result = await switchCrossAuthorizationTenant(authorizationId, row.targetTenantId, row.targetCode,
      () => ownsShellTransition(operation) && sameShellSession(original))
    if (!ownsShellTransition(operation)) return
    const current = readShellSession()
    const cross = readCrossTenantSession(storage)
    if (current.instance !== original.instance || current.source !== original.source
      || current.tenantCode !== row.targetCode || cross?.authorizationId !== authorizationId
      || cross.activeTenantCode !== row.targetCode || cross.homeTenantCode !== original.tenantCode
      || storage.getItem('fms_token') !== result.accessToken) {
      navigateForCurrentSession(operation)
      return
    }
    keepTheme()
    navigateFromTransition(operation, crossTenantLandingPath(result.permissions))
  } catch (error) {
    if (ownsShellTransition(operation) && sameShellSession(original)) {
      ElMessage.error(getApiErrorMessage(error, '企业切换失败'))
    }
    finishOrRecheckTransition(operation, original)
  }
}

async function returnHome() {
  const original = readShellSession()
  if (!original.crossReference || !shellReady.value || !sameShellSession(initialSession, original)) return
  const operation = beginShellTransition('return')
  try {
    const result = await returnCrossAuthorizationHome()
    if (!ownsShellTransition(operation)) return
    if (!sameShellSession(original)) {
      navigateForCurrentSession(operation)
      return
    }
    if (!result || !restoreHomeSession(storage, result)) {
      ElMessage.error('本企业会话已失效，请重新登录')
      finishOrRecheckTransition(operation, original)
      return
    }
    navigateFromTransition(operation, authenticatedLandingPath(result.menuActions))
  } catch (error) {
    if (ownsShellTransition(operation) && sameShellSession(original)) {
      ElMessage.error(getApiErrorMessage(error, '返回本企业失败'))
    }
    finishOrRecheckTransition(operation, original)
  }
}
async function loadNotices() {
  const generation = tenantQueryContext.generation
  if (!currentShellScope(generation) || noticePollGeneration === generation) return
  noticePollGeneration = generation
  try {
    const summary = await getNoticeUnreadSummary()
    if (!currentShellScope(generation)) return
    noticeSummary.value = summary
    noticeSummaryFailed.value = false
  } catch {
    if (currentShellScope(generation)) {
      noticeSummary.value = null
      noticeSummaryFailed.value = true
    }
  } finally {
    if (noticePollGeneration === generation) noticePollGeneration = undefined
  }
}
function startNoticePolling() {
  if (noticePollTimer !== undefined) return
  noticePollTimer = window.setInterval(() => { void loadNotices() }, NOTICE_POLL_INTERVAL_MS)
}
function stopNoticePolling() {
  if (noticePollTimer === undefined) return
  window.clearInterval(noticePollTimer)
  noticePollTimer = undefined
}
onMounted(() => {
  if (!shellReady.value) transitionFocus.value?.focus({ preventScroll: true })
  startNoticePolling()
  void loadNotices()
  void loadSwitchTargets()
  void refreshEnterpriseInformationAccess()
  window.addEventListener('focus', refreshEnterpriseInformationAccess)
  window.addEventListener('focus', refreshThemeOnFocus)
  window.addEventListener('storage', onShellStorageChange)
  window.addEventListener('pagehide', onShellPageHide)
  window.addEventListener('pageshow', onShellPageShow)
  const source = window.localStorage.getItem('fms_auth_source')
  if ((source === 'password-session' || source === 'wecom') && window.localStorage.getItem('fms_tenant') !== 'system') {
    if (source === 'password-session') {
      refreshPasswordIdle()
      document.addEventListener('visibilitychange', onSessionPageVisible)
    } else {
      const generation = tenantQueryContext.generation
      void getCurrentUser().then(result => {
        if (!currentShellScope(generation) || !activityInstance || window.localStorage.getItem('fms_login_instance') !== activityInstance) return
        if (result.wecomSession) { wecomActivityEligible = true; scheduleIdle(result.wecomSession) }
      }).catch(() => {})
    }
    activityEvents.forEach(name => window.addEventListener(name, onActualActivity, { passive: true }))
  }
})
onUnmounted(() => {
  enterpriseMounted = false
  clearEnterpriseInformationAccess()
  stopNoticePolling()
  window.removeEventListener('focus', refreshEnterpriseInformationAccess)
  window.removeEventListener('focus', refreshThemeOnFocus)
  window.removeEventListener('storage', onShellStorageChange)
  window.removeEventListener('pagehide', onShellPageHide)
  window.removeEventListener('pageshow', onShellPageShow)
  document.removeEventListener('visibilitychange', onSessionPageVisible)
  activityEvents.forEach(name => window.removeEventListener(name, onActualActivity))
  if (activityTimer !== undefined) window.clearTimeout(activityTimer)
  if (idleTimer !== undefined) window.clearTimeout(idleTimer)
  if (shellOperation !== undefined) finishTenantQueryContextChange(shellOperation)
})
</script>

<style scoped>
.top-bar { display: flex; align-items: center; gap: 12px; }
.top-bar-actions { display: inline-flex; align-items: center; justify-content: flex-end; gap: 8px; margin-left: auto; }
.cross-tenant-context { display: inline-flex; align-items: center; gap: 8px; }
.cross-tenant-context small { color: #6b7280; }
.tenant-switcher { margin-right: 4px; }
.switch-caret { margin-left: 6px; }
.shell-transition { align-self: center; width: 100%; padding: 24px; text-align: center; }
.shell-cache-suspended > .shell-session-content { display: none !important; }
.shell-transition h1 { font-size: 20px; font-weight: 600; }
</style>
