<template>
  <main class="login-page">
    <section class="login-brand">
      <h1>财务管理系统</h1>
      <p>企业、权限和登录基础能力</p>
    </section>
    <section class="login-panel">
      <h2>登录</h2>
      <el-form label-position="top">
        <el-form-item label="登录方式">
          <el-select v-model="accountMethod" placeholder="请选择登录方式">
            <el-option label="用户名" value="USERNAME" />
            <el-option label="手机号" value="PHONE" />
            <el-option label="邮箱" value="EMAIL" />
          </el-select>
        </el-form-item>
        <el-form-item label="账号">
          <el-input v-model="account" autocomplete="username" />
        </el-form-item>
        <el-form-item label="密码">
          <el-input
            v-model="password"
            type="password"
            autocomplete="current-password"
            show-password
          />
        </el-form-item>
        <el-form-item>
          <div>
            <el-checkbox v-model="rememberMe" @change="changeRemember"
              >记住登录方式和账号</el-checkbox
            >
            <p>仅在本机下次预填，不保存密码；登录有效期按系统规则执行</p>
            <p v-if="rememberedMethod">
              已记住方式：{{ rememberedMethod === 'wecom' ? '企业微信扫码' : '账号密码' }}
            </p>
          </div>
        </el-form-item>
        <el-button v-if="savedLoginLanding" type="primary" :loading="loading" :disabled="loading"
          @click="continueSavedLogin">继续进入</el-button>
        <el-button
          :type="rememberedMethod === 'wecom' ? 'default' : 'primary'"
          class="login-button"
          :loading="loading"
          :disabled="loading"
          @click="passwordLogin('enterprise')"
          >登录</el-button
        >
        <div>
          <el-button class="login-button" :disabled="loading" @click="passwordLogin('platform')">平台登录</el-button>
        </div>
        <el-form-item label="企业微信扫码企业编码">
          <el-input v-model="wecomTenantCode" />
        </el-form-item>
        <el-checkbox v-model="firstWecomVerification">首次申请时填写企业验证码</el-checkbox>
        <el-button
          class="wecom-button"
          :type="rememberedMethod === 'wecom' ? 'primary' : 'default'"
          :loading="loading"
          :disabled="loading"
          @click="startWecomLogin"
          >企业微信扫码登录</el-button
        >
        <template v-if="identityToken">
          <p v-if="availableTenants.length === 0">暂无有效企业，可联系管理员处理成员关系。</p>
          <el-form-item v-else label="选择企业">
            <el-select v-model="selectedTenant" placeholder="请选择企业" :disabled="loading">
              <el-option v-for="tenant in availableTenants" :key="tenant.tenantCode"
                :label="tenant.tenantName" :value="tenant.tenantCode" />
            </el-select>
          </el-form-item>
          <el-button v-if="availableTenants.length" :loading="loading" :disabled="!selectedTenant || loading"
            @click="completeTenantSelection">进入企业</el-button>
          <el-button :loading="loading" :disabled="loading" @click="logoutIdentity">退出登录</el-button>
        </template>
        <el-button link type="primary" :disabled="loading" @click="showRecovery = !showRecovery">密码恢复</el-button>
        <p v-if="wecomUnknownRequestId" role="status">申请 {{ wecomUnknownRequestId }} 的提交结果尚未确认，请重新登录后按此编号查询。</p>
        <PasswordRecoveryPanel v-else-if="showRecovery || identityToken" :token="identityToken" :disabled="loading" @completed="completeIdentityRecovery" />
      </el-form>
    </section>
  </main>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import PasswordRecoveryPanel from './password-recovery-panel.vue'
import { clearAuthStorage, getApiErrorMessage, getWecomAuthUrl, login, selectLoginTenant, wecomLogin, logoutIdentityOnly,
  verifyWecomPasswordRecovery, completeWecomPasswordRecovery, isRecoveryResultUnknown, isTenantSelectionUnconfirmed, isUnauthorizedError,
  type LoginResult, type PasswordLoginMethod } from '../api/p1'
import { authenticatedLandingPath } from '../router/navigation'
import { assetLabelPath, readAssetLabelTarget } from '../utils/asset-label-navigation'

const router = useRouter()
type LoginPreference = { method: 'password'; account: string; accountMethod?: PasswordLoginMethod } | { method: 'wecom' }
const preferenceKey = 'fms_login_preference'
const intentKey = 'fms_wecom_remember_intent'
const firstVerificationIntentKey = 'fms_wecom_first_verification_intent'
let lastPreferenceWarning = ''

function preferenceWarning(message: string) {
  if (lastPreferenceWarning !== message) ElMessage.warning(message)
  lastPreferenceWarning = message
}

function clearPreference() {
  let cleared = true
  for (const key of [preferenceKey, 'fms_login_account', 'fms_login_tenant']) {
    try {
      window.localStorage.removeItem(key)
    } catch {
      cleared = false
    }
  }
  if (!cleared) preferenceWarning('未能清除本机登录偏好，请检查浏览器设置')
  return cleared
}

function readPreference(): LoginPreference | undefined {
  for (const key of ['fms_login_account', 'fms_login_tenant']) {
    try {
      window.localStorage.removeItem(key)
    } catch {
      preferenceWarning('未能清除旧登录偏好，本次不会使用旧内容')
    }
  }
  try {
    const raw = window.localStorage.getItem(preferenceKey)
    if (raw === null) return
    const value = JSON.parse(raw)
    if (value && typeof value === 'object' && !Array.isArray(value)) {
      const keys = Object.keys(value)
      if (value.method === 'wecom' && keys.length === 1) return { method: 'wecom' }
      if (
        value.method === 'password' &&
        keys.every(key => key === 'method' || key === 'account' || key === 'accountMethod') &&
        typeof value.account === 'string' &&
        value.account.trim() &&
        (value.accountMethod === undefined || ['USERNAME', 'PHONE', 'EMAIL'].includes(value.accountMethod))
      )
        return { method: 'password', account: value.account, accountMethod: value.accountMethod }
    }
    clearPreference()
  } catch {
    preferenceWarning('本机登录偏好不可用，本次不预填')
    clearPreference()
  }
}

const savedPreference = readPreference()
const account = ref(savedPreference?.method === 'password' ? savedPreference.account : '')
const accountMethod = ref<PasswordLoginMethod | ''>(savedPreference?.method === 'password' ? savedPreference.accountMethod || '' : '')
const password = ref('')
const wecomTenantCode = ref('demo')
const identityToken = ref('')
const availableTenants = ref<LoginResult['tenants']>([])
const selectedTenant = ref('')
let authenticatedPreference: LoginPreference | undefined
const rememberMe = ref(Boolean(savedPreference))
const firstWecomVerification = ref(false)
const rememberedMethod = ref(savedPreference?.method)
const loading = ref(false)
const showRecovery = ref(false)
const wecomUnknownRequestId = ref('')

function clearIdentitySelection() {
  identityToken.value = ''
  availableTenants.value = []
  selectedTenant.value = ''
  authenticatedPreference = undefined
}

function completeIdentityRecovery() {
  clearIdentitySelection()
  password.value = ''
}

async function completeWecomRecovery(requestId: string, code: string, state: string) {
  loading.value = true
  showRecovery.value = true
  const storage = window.localStorage
  const loginInstance = storage.getItem('fms_login_instance')
  const tenant = storage.getItem('fms_tenant')
  const accessToken = storage.getItem('fms_token')
  const current = () => active && loginInstance === storage.getItem('fms_login_instance')
    && tenant === storage.getItem('fms_tenant')
    && (loginInstance !== null || accessToken === storage.getItem('fms_token'))
  let completionSubmitted = false
  try {
    const proof = await verifyWecomPasswordRecovery(state, code)
    if (!current()) return
    let newPassword: string, repeated: string
    try {
      const firstAnswer = await ElMessageBox.prompt('请设置新的登录密码。', '本人密码恢复', {
        inputType: 'password', confirmButtonText: '继续', cancelButtonText: '取消',
        inputValidator: value => (typeof value === 'string' && Array.from(value).length >= 8 && /[A-Z]/.test(value)
          && /[a-z]/.test(value) && /[0-9]/.test(value)) || '至少 8 位，并包含大小写字母和数字。'
      })
      newPassword = firstAnswer.value
      const secondAnswer = await ElMessageBox.prompt('请再次输入新密码。', '确认新密码', {
        inputType: 'password', confirmButtonText: '恢复密码', cancelButtonText: '取消',
        inputValidator: value => value === newPassword || '两次输入的新密码不一致。'
      })
      repeated = secondAnswer.value
    } catch { return }
    if (!current()) return
    if (!(Date.parse(proof.expiresAt) > Date.now())) {
      ElMessage.warning('扫码证明已过期，请重新验证。')
      return
    }
    completionSubmitted = true
    await completeWecomPasswordRecovery(requestId, proof.verificationToken, repeated)
    if (!current()) return
    completeIdentityRecovery()
    ElMessage.success('密码已恢复，请重新登录。')
  } catch (error) {
    if (!current()) return
    if (completionSubmitted && isRecoveryResultUnknown(error)) {
      wecomUnknownRequestId.value = requestId
      completeIdentityRecovery()
    } else {
      ElMessage.error(getApiErrorMessage(error, '恢复未完成，请重新发起扫码。'))
    }
  } finally { loading.value = false }
}
let active = true
onMounted(() => {
  try {
    const message = window.sessionStorage.getItem('fms_auth_notice')
    window.sessionStorage.removeItem('fms_auth_notice')
    if (message === '长时间未操作，已自动退出' || message === '会话已失效，请重新登录') ElMessage.warning(message)
  } catch { /* 本机提示不可用不改变认证状态。 */ }
})
onBeforeUnmount(() => {
  active = false
})

function changeRemember(value: unknown) {
  rememberMe.value = value === true
  if (!rememberMe.value) {
    rememberedMethod.value = undefined
    clearPreference()
    try {
      window.sessionStorage.removeItem(intentKey)
    } catch {
      preferenceWarning('未能清除本次记住选项，请检查浏览器设置')
    }
  }
}

function savePreference(value: LoginPreference) {
  if (!rememberMe.value) return
  try {
    const stored = value.method === 'password'
      ? { method: value.method, account: value.account, accountMethod: value.accountMethod }
      : { method: value.method }
    window.localStorage.setItem(preferenceKey, JSON.stringify(stored))
    rememberedMethod.value = value.method
  } catch {
    preferenceWarning('未能保存本机登录偏好，登录结果不受影响')
  }
}

function saveRememberIntent() {
  let cleared = false
  try {
    window.sessionStorage.removeItem(intentKey)
    cleared = true
  } catch {
    /* 仍可由本次写入覆盖旧值。 */
  }
  try {
    window.sessionStorage.setItem(intentKey, String(rememberMe.value))
    return true
  } catch {
    rememberMe.value = false
    if (!cleared) {
      try {
        window.sessionStorage.setItem(intentKey, 'false')
        cleared = true
      } catch {
        /* 无法确认旧意图已被覆盖。 */
      }
    }
    preferenceWarning(
      cleared
        ? '本次不记住登录方式和账号，仍可继续扫码'
        : '无法确认本次记住选项，请恢复浏览器存储或使用账号密码登录'
    )
    return cleared
  }
}

function takeRememberIntent() {
  let raw: string | null = null,
    read = false,
    cleared = false
  try {
    raw = window.sessionStorage.getItem(intentKey)
    read = true
  } catch {
    preferenceWarning('本次记住选项不可用，本次不记住登录方式和账号')
  }
  try {
    window.sessionStorage.removeItem(intentKey)
    cleared = true
  } catch {
    preferenceWarning('未能清除本次记住选项，本次不记住登录方式和账号')
  }
  if (raw !== null && raw !== 'true' && raw !== 'false')
    preferenceWarning('本次记住选项无效，本次不记住登录方式和账号')
  return read && cleared && raw === 'true'
}

class SessionStorageUnavailable extends Error {}

type SavedLoginLanding = { instance: string; path: string }
const savedLoginLanding = ref<SavedLoginLanding | null>(null)

async function openSavedLogin(landing: SavedLoginLanding) {
  try {
    const storage = window.localStorage
    if (storage.getItem('fms_login_instance') !== landing.instance || !storage.getItem('fms_token')) {
      savedLoginLanding.value = null
      if (active) ElMessage.warning('本机登录状态已变化，请重新登录')
      return
    }
    await router.replace(landing.path)
  } catch { /* 启动导航失败时，保留已经保存的会话供再次进入。 */ }
  if (active && router.currentRoute.value.path === '/login') {
    savedLoginLanding.value = landing
    ElMessage.warning('登录已完成，页面未打开。请点击「继续进入」。')
  }
}

async function continueSavedLogin() {
  const landing = savedLoginLanding.value
  if (loading.value || !landing) return
  loading.value = true
  try {
    await openSavedLogin(landing)
  } finally {
    loading.value = false
  }
}

function persistLogin(result: LoginResult, preference: LoginPreference) {
  const authenticatedTenant = result.user?.tenantCode
  if (
    typeof authenticatedTenant !== 'string' ||
    !authenticatedTenant.trim() ||
    typeof result.accessToken !== 'string' ||
    !result.accessToken ||
    typeof result.refreshToken !== 'string' ||
    !result.refreshToken ||
    !Array.isArray(result.tenants) ||
    !Array.isArray(result.permissions) ||
    result.permissions.some((permission) => typeof permission !== 'string') ||
    typeof result.forceChangePassword !== 'boolean'
  ) {
    throw new Error('登录结果不完整')
  }
  savedLoginLanding.value = null
  savePreference(preference)
  let instance: string
  try {
    clearAuthStorage()
    window.localStorage.setItem('fms_token', result.accessToken)
    window.localStorage.setItem('fms_refresh_token', result.refreshToken)
    window.localStorage.setItem('fms_auth_source', preference.method === 'password' ? 'password-session' : 'wecom')
    try { instance = window.crypto.randomUUID() }
    catch { instance = `${Date.now()}-${Math.random()}` }
    window.localStorage.setItem('fms_login_instance', instance)
    window.localStorage.setItem('fms_tenant', authenticatedTenant)
    window.localStorage.setItem('fms_auth_tenants', JSON.stringify(result.tenants))
    window.localStorage.setItem('fms_permissions', JSON.stringify(result.permissions))
    window.localStorage.setItem('fms_force_change_password', String(result.forceChangePassword))
  } catch {
    try { clearAuthStorage() } catch { /* 无法推定浏览器实际保存状态。 */ }
    throw new SessionStorageUnavailable()
  }
  if (result.forceChangePassword) {
    ElMessage.warning('当前账号需要修改初始密码')
  }
  const target = readAssetLabelTarget(router.currentRoute.value.query)
  const assetTarget = target?.tenantCode === authenticatedTenant && result.permissions.includes('asset:view') ? target : null
  const path = assetTarget ? router.resolve({
    path: result.forceChangePassword ? '/change-password' : assetLabelPath,
    query: assetTarget
  }).fullPath : result.forceChangePassword ? '/change-password' : authenticatedLandingPath(result.permissions)
  return openSavedLogin({ instance, path })
}

async function passwordLogin(target: 'enterprise' | 'platform') {
  if (loading.value) return
  if (!accountMethod.value) { ElMessage.error('请选择登录方式'); return }
  const submittedAccount = account.value
  const submittedMethod = accountMethod.value
  clearIdentitySelection()
  loading.value = true
  try {
    const result = await login({
      method: submittedMethod,
      account: submittedAccount,
      password: password.value,
      ...(target === 'platform' ? { tenantCode: 'system' } : {})
    })
    if (!active) return
    const preference: LoginPreference = { method: 'password', account: submittedAccount, accountMethod: submittedMethod }
    password.value = ''
    if (target === 'platform') {
      if (result.user?.tenantCode !== 'system') throw new Error('平台登录结果不完整')
      await persistLogin(result, preference)
      return
    }
    if (result.loginState === 'NO_TENANT' || result.loginState === 'SELECT_TENANT') {
      if (typeof result.identityToken !== 'string' || !result.identityToken || !Array.isArray(result.tenants)) {
        throw new Error('公共身份结果不完整')
      }
      savedLoginLanding.value = null
      try { clearAuthStorage() }
      catch { preferenceWarning('公共认证已成功，但未能清除本机旧会话，请检查浏览器设置') }
      identityToken.value = result.identityToken
      availableTenants.value = result.tenants
      authenticatedPreference = preference
      savePreference(preference)
      return
    }
    if (result.user?.tenantCode === 'system') throw new Error('企业登录结果不完整')
    await persistLogin(result, preference)
  } catch (error) {
    if (active) ElMessage.error(error instanceof SessionStorageUnavailable
      ? '认证已成功，但本机无法保存会话，请检查浏览器设置' : getApiErrorMessage(error, '登录失败，请检查账号和密码'))
  } finally {
    loading.value = false
  }
}

async function completeTenantSelection() {
  if (loading.value || !identityToken.value || !selectedTenant.value || !authenticatedPreference) return
  const ticket = identityToken.value
  const preference = authenticatedPreference
  const tenant = selectedTenant.value
  if (!availableTenants.value.some(candidate => candidate.tenantCode === tenant)) return
  loading.value = true
  try {
    const result = await selectLoginTenant(ticket, tenant)
    if (!active || identityToken.value !== ticket) return
    clearIdentitySelection()
    try {
      if (result.user?.tenantCode !== tenant) throw new Error('企业会话与本次选择不一致')
      await persistLogin(result, preference)
    } catch (error) {
      if (active) ElMessage.error(error instanceof SessionStorageUnavailable
        ? '已进入企业，但本机无法保存会话，请检查浏览器设置' : '进入企业的会话结果无法使用，请重新登录')
    }
  } catch (error) {
    if (!active || identityToken.value !== ticket) return
    if (isTenantSelectionUnconfirmed(error)) {
      // 响应丢失时原票据可能已消费，重新认证后才可继续选企。
      clearIdentitySelection()
      ElMessage.warning('进入企业的结果尚未确认，请重新登录')
    } else if (isUnauthorizedError(error)) {
      clearIdentitySelection()
      ElMessage.warning('登录已失效，请重新登录')
    } else {
      ElMessage.error(getApiErrorMessage(error, '进入企业失败，请重新选择'))
    }
  } finally {
    loading.value = false
  }
}

async function logoutIdentity() {
  if (loading.value || !identityToken.value) return
  const original = identityToken.value
  loading.value = true
  try {
    await logoutIdentityOnly(original)
    if (active && identityToken.value === original) {
      clearIdentitySelection()
    }
  } catch {
    if (active && identityToken.value === original) {
      clearIdentitySelection()
      ElMessage.warning('服务端退出结果未确认，请重新登录')
    }
  } finally { loading.value = false }
}

async function startWecomLogin() {
  if (loading.value) return
  loading.value = true
  try {
    const result = await getWecomAuthUrl(wecomTenantCode.value)
    if (!active) return
    const target = new URL(result.authUrl)
    if (target.protocol !== 'https:' || target.username || target.password)
      throw new Error('授权链接无效')
    if (!saveRememberIntent()) {
      loading.value = false
      return
    }
    try {
      window.sessionStorage.removeItem(firstVerificationIntentKey)
      window.sessionStorage.setItem(firstVerificationIntentKey, firstWecomVerification.value ? '1' : '0')
    } catch { throw new Error('本次扫码选项不可用') }
    window.location.assign(result.authUrl)
  } catch {
    if (active) ElMessage.error('暂时无法发起企业微信登录，请重新扫码')
    loading.value = false
  }
}

async function completeWecomLogin(code: string, state: string, firstVerification: boolean) {
  loading.value = true
  let verificationCode = ''
  try {
    if (firstVerification) {
      try {
        const answer = await ElMessageBox.prompt('请填写企业验证码。', '首次企微登录申请', {
          inputType: 'password', inputPlaceholder: '企业验证码', confirmButtonText: '继续',
          cancelButtonText: '取消', distinguishCancelAndClose: true
        })
        verificationCode = answer.value || ''
      } catch { return }
    }
    const result = await wecomLogin({ state, code, ...(verificationCode ? { verificationCode } : {}) })
    if (!active) return
    if (result.loginState === 'PENDING_REVIEW') {
      ElMessage.success('首次登录申请已提交，等待管理员审核。')
      return
    }
    await persistLogin(result, { method: 'wecom' })
  } catch {
    if (active) ElMessage.error('企业微信登录未完成，请重新扫码')
  } finally {
    verificationCode = ''
    loading.value = false
  }
}

function consumeWecomCallback() {
  const callbackUrl = new URL(window.location.href)
  const codes = callbackUrl.searchParams.getAll('code')
  const states = callbackUrl.searchParams.getAll('state')
  if (codes.length || states.length) {
    callbackUrl.searchParams.delete('code')
    callbackUrl.searchParams.delete('state')
    window.history.replaceState(
      window.history.state,
      '',
      `${callbackUrl.pathname}${callbackUrl.search}${callbackUrl.hash}`
    )
    let recoveryRequestId = ''
    try {
      recoveryRequestId = window.sessionStorage.getItem('fms_wecom_recovery_intent') || ''
      window.sessionStorage.removeItem('fms_wecom_recovery_intent')
    } catch { /* 本机存储只决定回调来源，后端校验独立恢复用途。 */ }
    if (recoveryRequestId) {
      if (/^[1-9][0-9]{0,18}$/.test(recoveryRequestId) && codes.length === 1 && states.length === 1
          && codes[0].trim() && states[0].trim()) {
        void completeWecomRecovery(recoveryRequestId, codes[0], states[0])
      } else ElMessage.error('企业微信恢复信息不完整，请重新扫码。')
      return
    }
    rememberMe.value = takeRememberIntent()
    let firstVerification = false
    try {
      firstVerification = window.sessionStorage.getItem(firstVerificationIntentKey) === '1'
      window.sessionStorage.removeItem(firstVerificationIntentKey)
    } catch { /* 该选项仅控制界面，不构成身份或验证证明。 */ }
    if (codes.length === 1 && states.length === 1 && codes[0].trim() && states[0].trim()) {
      void completeWecomLogin(codes[0], states[0], firstVerification)
    } else {
      ElMessage.error('企业微信登录信息不完整，请重新扫码')
    }
  }
}

consumeWecomCallback()
</script>
