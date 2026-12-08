<template>
  <main class="change-password-page">
    <section class="change-password-panel">
      <h1>修改密码</h1>
      <p>可修改登录密码，也可查看本人待处理的密码恢复申请。</p>
      <el-form label-position="top" @submit.prevent="submit">
        <el-form-item label="当前密码" required>
          <el-input v-model="oldPassword" type="password" autocomplete="current-password" :disabled="saving || changeUnknown" show-password />
        </el-form-item>
        <el-form-item label="新密码" required>
          <el-input v-model="newPassword" type="password" autocomplete="new-password" :disabled="saving || changeUnknown" show-password />
        </el-form-item>
        <el-form-item label="确认新密码" required>
          <el-input v-model="confirmedPassword" type="password" autocomplete="new-password" :disabled="saving || changeUnknown" show-password />
        </el-form-item>
        <el-button native-type="submit" type="primary" :loading="saving" :disabled="changeUnknown">确认修改</el-button>
      </el-form>
      <template v-if="changeUnknown">
        <p role="status">修改结果尚未确认，请重新登录核实。</p>
        <el-button @click="endChangedSession">重新登录</el-button>
      </template>
      <PasswordRecoveryPanel v-else :token="recoveryToken" :disabled="saving" @completed="endChangedSession" />
    </section>
  </main>
</template>

<script setup lang="ts">
import { onUnmounted, ref } from 'vue'
import { isAxiosError } from 'axios'
import { ElMessage } from 'element-plus'
import { useRouter } from 'vue-router'
import PasswordRecoveryPanel from './password-recovery-panel.vue'
import { changePassword, clearAuthStorage, getApiErrorMessage } from '../api/p1'
import { CROSS_SESSION_STORAGE_KEY } from '../utils/cross-tenant-session'
import { readAssetLabelTarget } from '../utils/asset-label-navigation'

const router = useRouter()
const oldPassword = ref('')
const newPassword = ref('')
const confirmedPassword = ref('')
const saving = ref(false)
const changeUnknown = ref(false)
const storage = window.localStorage
const recoveryToken = ref(storage.getItem('fms_token') || '')
const loginInstance = storage.getItem('fms_login_instance')
const tenant = storage.getItem('fms_tenant')
const crossSession = storage.getItem(CROSS_SESSION_STORAGE_KEY)
let active = true

function currentSession() {
  const token = storage.getItem('fms_token')
  return active && token !== null && storage.getItem('fms_login_instance') === loginInstance
    && storage.getItem('fms_tenant') === tenant && storage.getItem(CROSS_SESSION_STORAGE_KEY) === crossSession
    && (loginInstance !== null || token === recoveryToken.value)
}

async function endChangedSession() {
  if (!currentSession()) return
  const target = readAssetLabelTarget(router.currentRoute.value.query)
  clearAuthStorage()
  recoveryToken.value = ''
  await router.replace(target?.tenantCode === tenant ? { path: '/login', query: target } : '/login')
}

function clearPasswordInputs() {
  oldPassword.value = ''
  newPassword.value = ''
  confirmedPassword.value = ''
}

onUnmounted(() => {
  active = false
  recoveryToken.value = ''
  clearPasswordInputs()
})

async function submit() {
  if (saving.value || changeUnknown.value || !currentSession()) return
  if (!oldPassword.value || !newPassword.value || !confirmedPassword.value) {
    ElMessage.warning('请填写当前密码和新密码')
    return
  }
  if (newPassword.value !== confirmedPassword.value) {
    ElMessage.warning('两次输入的新密码不一致')
    return
  }
  if (Array.from(newPassword.value).length < 8) {
    ElMessage.warning('新密码长度不能少于 8 位')
    return
  }
  saving.value = true
  try {
    await changePassword({ oldPassword: oldPassword.value, newPassword: newPassword.value })
    if (!currentSession()) return
    ElMessage.success('密码已修改，请重新登录')
    await endChangedSession()
  } catch (error) {
    if (!currentSession()) return
    changeUnknown.value = isAxiosError(error) && (!error.response || error.response.status >= 500)
    if (!changeUnknown.value) ElMessage.error(getApiErrorMessage(error, '修改密码失败，请稍后重试'))
  } finally {
    clearPasswordInputs()
    saving.value = false
  }
}
</script>

<style scoped>
.change-password-page { min-height: 100vh; display: grid; place-items: center; background: #f4f7fb; padding: 24px; }
.change-password-panel { width: min(100%, 420px); padding: 32px; border-radius: 12px; background: #fff; box-shadow: 0 10px 30px rgb(31 45 61 / 12%); }
.change-password-panel h1 { margin: 0; color: #1f2d3d; }
.change-password-panel p { margin: 12px 0 24px; color: #6b7280; line-height: 1.6; }
</style>
