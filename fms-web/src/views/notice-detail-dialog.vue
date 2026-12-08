<template>
  <el-dialog :model-value="true" title="通知详情" @close="emit('close')">
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-else-if="!detail" role="status">正在读取通知</p>
    <template v-else>
      <h3 v-if="detail.title">{{ detail.title }}</h3>
      <p v-if="detail.occurredAt"><time :datetime="detail.occurredAt">{{ displayTime }}</time></p>
      <p v-if="detail.content" class="notice-content">{{ detail.content }}</p>
      <dl v-if="delivery" class="notice-delivery">
        <dt>站内通知</dt><dd>{{ delivery.inApp }}</dd>
        <dt>企业微信通知</dt><dd>{{ delivery.wecom }}</dd>
      </dl>
      <p v-if="targetError" role="alert">{{ targetError }}</p>
      <el-button v-if="canOpenTarget" type="primary" :loading="openingTarget" @click="openTarget">查看相关业务</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { isNavigationFailure, NavigationFailureType, useRouter } from 'vue-router'
import { getApiErrorMessage, getNoticeDetail, markNoticeRead, type NoticeDetail } from '../api/p1'
import { noticeTargetLocation } from '../utils/notice-target-filter'
import { tenantQueryContext } from '../utils/tenant-query-context'

const props = defineProps<{ noticeId: string }>()
const emit = defineEmits<{ close: []; read: [] }>()
const router = useRouter()
const detail = ref<NoticeDetail | null>(null)
const error = ref('')
const targetError = ref('')
const openingTarget = ref(false)
const generation = tenantQueryContext.generation
const tenantCode = window.localStorage.getItem('fms_tenant')
let mounted = true
const isCurrent = () => mounted && generation === tenantQueryContext.generation && !tenantQueryContext.changing
const canOpenTarget = computed(() => noticeTargetLocation(detail.value?.target ?? null, tenantCode) !== null)
const displayTime = computed(() => detail.value?.occurredAt
  ? new Date(detail.value.occurredAt).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hourCycle: 'h23' })
  : '')
const wecomDeliveryLabels = new Map([
  ['PENDING', '等待发送'],
  ['CLAIMED', '等待发送'],
  ['IN_FLIGHT', '等待发送结果'],
  ['RETRY_WAIT', '等待重试'],
  ['ACCEPTED', '企业微信已受理'],
  ['FAILED', '发送失败'],
  ['UNKNOWN', '发送结果待核实'],
  ['BLOCKED', '本次发送已阻止'],
  ['SKIPPED_PREFERENCE', '按当时的通知偏好未发送'],
  ['CHANNEL_UNPROVEN', '发送条件未确认']
])
const delivery = computed(() => {
  const current = detail.value?.delivery
  if (!current) return null
  return {
    inApp: current.inApp === 'CREATED' ? '已生成' : '状态待核实',
    wecom: wecomDeliveryLabels.get(current.wecom) ?? '状态待核实'
  }
})

watch(() => tenantQueryContext.generation, () => emit('close'), { flush: 'sync' })
onUnmounted(() => { mounted = false })
onMounted(async () => {
  try {
    const result = await getNoticeDetail(props.noticeId)
    if (!isCurrent()) return
    if (result.noticeId !== props.noticeId) throw new Error('通知引用不一致')
    if (!result.isRead) {
      await markNoticeRead(props.noticeId)
      if (!isCurrent()) return
      emit('read')
    }
    detail.value = result
  } catch (cause) {
    if (isCurrent()) error.value = getApiErrorMessage(cause, '通知详情暂时无法读取')
  }
})

async function openTarget() {
  const selected = detail.value?.target
  if (!isCurrent() || !selected || openingTarget.value) return
  openingTarget.value = true
  targetError.value = ''
  try {
    const current = await getNoticeDetail(props.noticeId)
    if (!isCurrent()) return
    if (current.noticeId !== props.noticeId) throw new Error('通知引用不一致')
    detail.value = current
    const target = current.target
    const location = noticeTargetLocation(target, tenantCode)
    if (!target || !location || target.type !== selected.type || target.ref !== selected.ref) {
      targetError.value = '原通知链接已失效，请在通知中心重新查看。'
      return
    }
    const failure = await router.push(location)
    if (!isCurrent()) return
    if (failure && !isNavigationFailure(failure, NavigationFailureType.duplicated)) {
      targetError.value = '相关业务页面未打开，请重试。'
    } else {
      emit('close')
    }
  } catch (cause) {
    if (isCurrent()) {
      detail.value = null
      error.value = getApiErrorMessage(cause, '暂时无法打开相关业务')
    }
  } finally {
    if (isCurrent()) openingTarget.value = false
  }
}
</script>

<style scoped>
.notice-content { white-space: pre-wrap; overflow-wrap: anywhere; }
.notice-delivery { display: grid; grid-template-columns: max-content 1fr; gap: 4px 12px; margin: 12px 0; }
.notice-delivery dd { margin: 0; }
</style>
