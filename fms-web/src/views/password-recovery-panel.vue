<template>
  <section class="recovery-panel">
    <template v-if="token">
      <el-input v-model="searchId" aria-label="申请编号（选填）" placeholder="申请编号（选填）" :disabled="loading || disabled || Boolean(unknownRequestId)" />
      <el-button link type="primary" :loading="loading" :disabled="disabled || Boolean(unknownRequestId)" @click="loadRequests()">查看本人密码恢复申请</el-button>
    </template>
    <p v-if="unknownRequestId" role="status">申请 {{ unknownRequestId }} 的提交结果尚未确认，请重新登录后按此编号查询。</p>
    <template v-if="loaded">
      <p v-if="requests.length === 0">暂无待处理申请。</p>
      <p v-if="queriedId && requests.length">申请状态：{{ requests[0].state === 'COMPLETED' ? '已完成' : '待处理' }}</p>
      <template v-if="requests.some(item => item.state === 'PENDING')">
        <el-select v-model="selected" aria-label="待处理申请" placeholder="选择待处理申请" :disabled="loading || disabled || Boolean(unknownRequestId)">
          <el-option v-for="item in requests.filter(row => row.state === 'PENDING')" :key="item.recoveryRequestId"
            :label="`申请 ${item.recoveryRequestId} · ${item.requestedAt}`" :value="item.recoveryRequestId" />
        </el-select>
        <el-input v-model="currentPassword" type="password" autocomplete="current-password" aria-label="当前密码" placeholder="当前密码" :disabled="loading || disabled" show-password />
        <el-input v-model="newPassword" type="password" autocomplete="new-password" aria-label="新密码" placeholder="新密码" :disabled="loading || disabled" show-password />
        <el-input v-model="confirmedPassword" type="password" autocomplete="new-password" aria-label="确认新密码" placeholder="确认新密码" :disabled="loading || disabled" show-password />
        <el-button type="primary" :loading="loading" :disabled="disabled || !selected || Boolean(unknownRequestId)" @click="complete">确认恢复密码</el-button>
      </template>
      <div v-if="!queriedId && total > 20">
        <el-button :disabled="page <= 1 || loading || disabled || Boolean(unknownRequestId)" @click="loadRequests(page - 1)">上一页</el-button>
        <span>第 {{ page }} 页</span>
        <el-button :disabled="page * 20 >= total || loading || disabled || Boolean(unknownRequestId)" @click="loadRequests(page + 1)">下一页</el-button>
      </div>
    </template>
    <el-input v-if="!selected" v-model="scanRequestId" placeholder="密码恢复申请编号" />
    <el-input v-model="entryReference" placeholder="已绑定的企微应用入口编号" />
    <el-button :loading="loading" :disabled="disabled || !entryReference || !(selected || scanRequestId) || Boolean(unknownRequestId)"
      @click="startRecoveryScan">用已绑定的企业微信验证本人</el-button>
  </section>
</template>

<script setup lang="ts">
import { onUnmounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { completeMyPasswordRecovery, getApiErrorMessage, isRecoveryResultUnknown,
  listMyRecoveryRequests, startWecomPasswordRecovery, type RecoveryRequestItem } from '../api/p1'

const props = defineProps<{ token: string; disabled?: boolean }>()
const emit = defineEmits<{ completed: [] }>()
const requests = ref<RecoveryRequestItem[]>([])
const searchId = ref('')
const queriedId = ref('')
const page = ref(1)
const total = ref(0)
const selected = ref('')
const scanRequestId = ref('')
const entryReference = ref('')
const currentPassword = ref('')
const newPassword = ref('')
const confirmedPassword = ref('')
const loading = ref(false)
const loaded = ref(false)
const unknownRequestId = ref('')
let current = 0

function clearPasswords() {
  currentPassword.value = ''
  newPassword.value = ''
  confirmedPassword.value = ''
}

function clearRequests() {
  requests.value = []
  selected.value = ''
  queriedId.value = ''
  total.value = 0
  page.value = 1
  loaded.value = false
}

function resetContext() {
  current += 1
  loading.value = false
  unknownRequestId.value = ''
  searchId.value = ''
  scanRequestId.value = ''
  entryReference.value = ''
  clearRequests()
  clearPasswords()
}

watch(() => props.token, resetContext, { flush: 'sync' })
onUnmounted(resetContext)

async function loadRequests(nextPage = 1) {
  if (!props.token || props.disabled || loading.value || unknownRequestId.value) return
  const requestContext = current
  const requestId = searchId.value.trim()
  const requestPage = requestId ? 1 : nextPage
  loading.value = true
  clearPasswords()
  try {
    const result = await listMyRecoveryRequests(props.token, requestPage, 20, requestId || undefined)
    if (requestContext !== current) return
    requests.value = result.records
    total.value = result.total
    queriedId.value = requestId
    page.value = requestPage
    selected.value = ''
    loaded.value = true
  } catch (error) {
    if (requestContext === current) {
      clearRequests()
      ElMessage.error(getApiErrorMessage(error, '恢复申请暂不可读取，请稍后重试'))
    }
  } finally {
    if (requestContext === current) loading.value = false
  }
}

async function complete() {
  if (!props.token || props.disabled || loading.value || unknownRequestId.value || !selected.value) return
  if (!currentPassword.value || !newPassword.value || newPassword.value !== confirmedPassword.value) {
    ElMessage.warning('请填写当前密码和一致的新密码。')
    return
  }
  const requestContext = current
  const requestId = selected.value
  loading.value = true
  try {
    await completeMyPasswordRecovery(requestId, currentPassword.value, newPassword.value)
    if (requestContext !== current) return
    ElMessage.success('密码已恢复，请重新登录。')
    emit('completed')
  } catch (error) {
    if (requestContext !== current) return
    if (isRecoveryResultUnknown(error)) {
      unknownRequestId.value = requestId
      clearRequests()
    } else {
      ElMessage.error(getApiErrorMessage(error, '恢复未完成，请检查后重试。'))
    }
  } finally {
    if (requestContext === current) {
      clearPasswords()
      loading.value = false
    }
  }
}

async function startRecoveryScan() {
  const requestId = selected.value || scanRequestId.value
  if (props.disabled || loading.value || unknownRequestId.value || !entryReference.value || !requestId) return
  const requestContext = current
  loading.value = true
  try {
    const result = await startWecomPasswordRecovery(requestId, entryReference.value, props.token || undefined)
    if (requestContext !== current) return
    const target = new URL(result.authorizationUrl)
    if (target.protocol !== 'https:' || target.host !== 'login.work.weixin.qq.com' || target.username || target.password
        || !(Date.parse(result.expiresAt) > Date.now())) throw new Error('授权链接无效')
    // 回调只携带公开申请编号，扫码材料和证明不进入浏览器存储。
    window.sessionStorage.setItem('fms_wecom_recovery_intent', requestId)
    window.location.assign(target.href)
  } catch (error) {
    if (requestContext === current) ElMessage.error(getApiErrorMessage(error, '暂时无法发起企业微信密码恢复。'))
  } finally {
    if (requestContext === current) loading.value = false
  }
}
</script>

<style scoped>
.recovery-panel { display: grid; gap: 10px; margin-top: 18px; }
.recovery-panel p { color: #6b7280; line-height: 1.5; }
</style>
