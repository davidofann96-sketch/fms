<template>
  <section class="page-stack">
    <div class="page-header">
      <div><h2>通知中心</h2><p>查看和管理本人收到的系统通知。</p></div>
      <div class="row-actions">
        <el-button @click="preferencesVisible = true">偏好设置</el-button>
        <el-button type="primary" :disabled="rows.length === 0" @click="readAll">全部已读</el-button>
        <el-button type="danger" :disabled="selected.length === 0" @click="removeSelected">批量删除</el-button>
      </div>
    </div>
    <el-form class="filter-bar" :inline="true">
      <el-form-item label="类型"><el-select v-model="type" clearable placeholder="全部类型"><el-option v-for="item in typeOptions" :key="item.value" :label="item.label" :value="item.value" /></el-select></el-form-item>
      <el-form-item label="状态"><el-select v-model="status"><el-option label="全部" value="all" /><el-option label="未读" value="unread" /><el-option label="已读" value="read" /></el-select></el-form-item>
      <el-form-item label="时间范围"><el-date-picker v-model="dateRange" type="daterange" value-format="YYYY-MM-DD" /></el-form-item>
      <el-form-item><el-button @click="reset">重置</el-button></el-form-item>
    </el-form>
    <el-table v-loading="loading" :data="rows" border :empty-text="loadError || '暂无通知'" @selection-change="selected = $event">
      <el-table-column type="selection" width="48" />
      <el-table-column label="类型" width="150"><template #default="{ row }"><el-tag>{{ typeName(row.type) }}</el-tag></template></el-table-column>
      <el-table-column label="标题" min-width="180"><template #default="{ row }"><el-button link type="primary" @click="activeNoticeId = row.id">{{ row.title || '查看通知' }}</el-button></template></el-table-column>
      <el-table-column label="时间" width="180"><template #default="{ row }">{{ formatTime(row.createdAt) }}</template></el-table-column>
      <el-table-column label="状态" width="90"><template #default="{ row }"><el-tag :type="row.read ? 'info' : 'success'">{{ row.read ? '已读' : '未读' }}</el-tag></template></el-table-column>
      <el-table-column label="操作" width="180" fixed="right"><template #default="{ row }"><div class="row-actions"><el-button size="small" :disabled="row.read" @click="read(row)">标记已读</el-button><el-button size="small" type="danger" plain @click="remove(row)">删除</el-button></div></template></el-table-column>
    </el-table>
    <el-pagination v-if="!loading && !loadError" v-model:current-page="page" :page-size="20" :total="total" layout="total, prev, pager, next" @current-change="load" />
    <NoticeDetailDialog v-if="activeNoticeId" :key="activeNoticeId" :notice-id="activeNoticeId" @close="activeNoticeId = null" @read="load" />

    <el-drawer v-model="preferencesVisible" title="通知偏好设置" size="560px" @open="loadPreferences">
      <p class="preference-tip">渠道总开关和类型开关同时开启时，才会发送该类型通知。</p>
      <p v-if="preferencesError" role="alert">{{ preferencesError }}</p>
      <div v-if="channels" class="channel-options">
        <span>站内通知 <el-switch :model-value="channels.inAppEnabled" :disabled="savingPreference" @change="setChannel('inAppEnabled', $event)" /></span>
        <span>企业微信通知 <el-tooltip :content="wecomHint" :disabled="availability === 'AVAILABLE'"><span><el-switch :model-value="channels.wecomEnabled" :disabled="savingPreference || availability !== 'AVAILABLE'" @change="setChannel('wecomEnabled', $event)" /></span></el-tooltip></span>
        <small v-if="!channels.configured">当前使用默认设置</small>
      </div>
      <el-table :data="preferences" border>
        <el-table-column label="通知类型" min-width="210"><template #default="{ row }">{{ typeName(row.type) }}</template></el-table-column>
        <el-table-column label="站内通知" width="120"><template #default="{ row }"><el-switch :model-value="row.inAppEnabled" :disabled="savingPreference" @change="setTypePreference(row, 'inAppEnabled', $event)" /></template></el-table-column>
        <el-table-column label="企业微信通知" width="155"><template #default="{ row }"><el-tooltip :content="wecomHint" :disabled="availability === 'AVAILABLE'"><span><el-switch :model-value="row.wecomEnabled" :disabled="savingPreference || availability !== 'AVAILABLE'" @change="setTypePreference(row, 'wecomEnabled', $event)" /></span></el-tooltip></template></el-table-column>
      </el-table>
      <p class="preference-tip">企业微信通知需要企业启用并绑定当前账号。</p>
    </el-drawer>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { deleteNotice, deleteNoticeBatch, getApiErrorMessage, getNoticeChannelAvailability, getNoticeChannelPreference, listNoticePage, listNoticePreferences, markAllNoticesRead, markNoticeRead, NoticeChannelAvailability, NoticeChannelPreference, NoticePreference, NoticeRecord, updateNoticeChannelPreference, updateNoticePreference } from '../api/p1'
import { tenantQueryContext } from '../utils/tenant-query-context'
import NoticeDetailDialog from './notice-detail-dialog.vue'

const rows = ref<NoticeRecord[]>([])
const activeNoticeId = ref<string | null>(null)
const loading = ref(false)
const loadError = ref('')
let listRequest = 0
let mounted = true
const isCurrent = (generation: number) => mounted && !tenantQueryContext.changing && generation === tenantQueryContext.generation
const type = ref('')
const status = ref('all')
const dateRange = ref<string[]>([])
const selected = ref<NoticeRecord[]>([])
const page = ref(1)
const total = ref(0)
const preferencesVisible = ref(false)
const preferences = ref<NoticePreference[]>([])
const channels = ref<NoticeChannelPreference | null>(null)
const availability = ref<NoticeChannelAvailability>('UNKNOWN')
const preferencesError = ref('')
const savingPreference = ref(false)
let preferenceRequest = 0
let preferenceWrite = 0
const wecomHint = computed(() => availability.value === 'UNBOUND' ? '请先绑定并启用当前账户的企业微信员工' : availability.value === 'MODULE_DISABLED' ? '本企业尚未启用企业微信模块' : availability.value === 'APP_DISABLED' ? '本企业的企业微信应用尚未启用' : availability.value === 'UNAVAILABLE' ? '当前企业微信渠道不可用' : '企业微信接收状态尚未确认')
const typeOptions = [
  { value: 'VOUCHER_PENDING_REVIEW', label: '凭证待复核' }, { value: 'VOUCHER_REVIEW_RETURNED', label: '凭证复核退回' },
  { value: 'VOUCHER_POSTED', label: '凭证已记账' }, { value: 'EXTERNAL_VOUCHER_CHANGED', label: '外部凭证变更' },
  { value: 'EXTERNAL_CODE_PENDING_MAPPING', label: '外部编码待映射' },
  { value: 'CLOSING_REMINDER', label: '结账提醒' }, { value: 'CLOSING_COMPLETED', label: '结账完成' },
  { value: 'REPORT_PENDING_REVIEW', label: '报表待复核' }, { value: 'CLOSING_FAILED', label: '结账失败' },
  { value: 'DEPRECIATION_PENDING', label: '折旧待计提' }, { value: 'AGED_ASSET_REMINDER', label: '逾龄资产提醒' },
  { value: 'CROSS_AUTHORIZATION_EXPIRED', label: '授权已过期' }, { value: 'CROSS_AUTHORIZATION_REVOKED', label: '授权被撤销' },
  { value: 'TENANT_INITIALIZATION_COMPLETED', label: '企业初始化完成' }, { value: 'PASSWORD_EXPIRING', label: '密码即将过期' },
  { value: 'V11_AUTO_DEPRECIATION_SUCCESS', label: '自动折旧成功' },
  { value: 'V11_AUTO_DEPRECIATION_FAILURE', label: '自动折旧部分失败／失败' },
  { value: 'V11_ASSET_MANUAL_EXCEPTION', label: '待人工处理异常' },
  { value: 'V11_FUND_ASSOCIATION_PENDING', label: '待确认关联' },
  { value: 'V11_ACCOUNTING_SOURCE_PENDING', label: '会计来源待处理' },
  { value: 'V11_ACCOUNTING_RULE_MISSING', label: '会计规则未配置' },
  { value: 'V11_ACCOUNTING_RULE_PRIORITY_CONFLICT', label: '同优先级规则冲突' },
  { value: 'V11_SUBJECT_AUX_RESOLUTION_FAILED', label: '科目／辅助核算解析失败' },
  { value: 'V11_AUTO_VOUCHER_FAILED', label: '自动制证失败' },
  { value: 'V11_AUTO_VOUCHER_RETRY_FAILED', label: '自动重试失败' },
  { value: 'V11_AUTO_VOUCHER_MANUAL_TAKEOVER', label: '自动生成进入人工接管' },
  { value: 'WECOM_BINDING_PENDING_REVIEW', label: '企业微信绑定待审核' }
]
const typeName = (value: string) => typeOptions.find((item) => item.value === value)?.label || '系统通知'
const formatTime = (value: string) => value ? value.replace('T', ' ').slice(0, 19) : '-'
async function load() {
  const generation = tenantQueryContext.generation
  if (!isCurrent(generation)) return
  const request = ++listRequest
  loading.value = true
  loadError.value = ''
  rows.value = []
  total.value = 0
  selected.value = []
  try {
    const result = await listNoticePage({
      page: page.value,
      type: type.value || undefined,
      read: status.value === 'all' ? undefined : status.value === 'read',
      fromDate: dateRange.value?.[0],
      toDate: dateRange.value?.[1]
    })
    if (request !== listRequest || !isCurrent(generation)) return
    rows.value = result.records
    total.value = result.total
  } catch (error) {
    if (request === listRequest && isCurrent(generation)) loadError.value = getApiErrorMessage(error, '通知暂时无法读取')
  } finally {
    if (request === listRequest) loading.value = false
  }
}

function clearPreferences() {
  preferenceRequest++
  preferences.value = []
  channels.value = null
  availability.value = 'UNKNOWN'
  preferencesError.value = ''
}

async function loadPreferences() {
  const generation = tenantQueryContext.generation
  if (!isCurrent(generation) || !preferencesVisible.value) return
  clearPreferences()
  const request = preferenceRequest
  try {
    const [types, channelSettings, currentAvailability] = await Promise.all([
      listNoticePreferences(), getNoticeChannelPreference(), getNoticeChannelAvailability()
    ])
    if (!isCurrent(generation) || request !== preferenceRequest) return
    preferences.value = types
    channels.value = channelSettings
    availability.value = currentAvailability
  } catch (error) {
    if (isCurrent(generation) && request === preferenceRequest) {
      preferencesError.value = getApiErrorMessage(error, '通知偏好加载失败')
    }
  }
}

type PreferenceChannel = 'inAppEnabled' | 'wecomEnabled'
type SwitchValue = string | number | boolean

function canSet(channel: PreferenceChannel, value: SwitchValue): value is boolean {
  return preferencesVisible.value && !savingPreference.value && !tenantQueryContext.changing
    && typeof value === 'boolean' && (channel !== 'wecomEnabled' || availability.value === 'AVAILABLE')
}

function setChannel(channel: PreferenceChannel, value: SwitchValue) {
  const current = channels.value
  if (!current || !canSet(channel, value) || current[channel] === value) return
  const payload = { inAppEnabled: current.inAppEnabled, wecomEnabled: current.wecomEnabled, [channel]: value }
  return savePreference(() => updateNoticeChannelPreference(payload), saved => { channels.value = saved })
}

function setTypePreference(row: NoticePreference, channel: PreferenceChannel, value: SwitchValue) {
  if (!preferences.value.includes(row) || !canSet(channel, value) || row[channel] === value) return
  const payload = { inAppEnabled: row.inAppEnabled, wecomEnabled: row.wecomEnabled, [channel]: value }
  return savePreference(() => updateNoticePreference(row.type, payload), saved => {
    preferences.value = preferences.value.map(current => current.type === row.type ? saved : current)
  })
}

async function savePreference<T>(save: () => Promise<T>, apply: (result: T) => void) {
  const generation = tenantQueryContext.generation
  if (!isCurrent(generation)) return
  const request = preferenceRequest
  const write = ++preferenceWrite
  savingPreference.value = true
  try {
    const saved = await save()
    if (!isCurrent(generation)) return
    if (preferencesVisible.value) {
      if (request === preferenceRequest) apply(saved)
      else await loadPreferences()
      if (isCurrent(generation) && preferencesVisible.value) ElMessage.success('通知偏好已保存')
    }
  } catch (error) {
    if (isCurrent(generation) && preferencesVisible.value) {
      ElMessage.error(getApiErrorMessage(error, '通知偏好保存失败'))
      await loadPreferences()
    }
  } finally {
    if (write === preferenceWrite) savingPreference.value = false
  }
}
async function read(row: NoticeRecord) {
  const generation = tenantQueryContext.generation
  if (!isCurrent(generation) || !rows.value.includes(row)) return
  try {
    await markNoticeRead(row.id)
    if (isCurrent(generation)) await load()
  } catch (error) {
    if (isCurrent(generation)) ElMessage.error(getApiErrorMessage(error, '标记已读失败'))
  }
}

async function readAll() {
  const generation = tenantQueryContext.generation
  if (!isCurrent(generation)) return
  try {
    await markAllNoticesRead()
    if (!isCurrent(generation)) return
    ElMessage.success('全部通知已标记为已读')
    await load()
  } catch (error) {
    if (isCurrent(generation)) ElMessage.error(getApiErrorMessage(error, '全部已读失败'))
  }
}
async function remove(row: NoticeRecord) {
  const generation = tenantQueryContext.generation
  try {
    await ElMessageBox.confirm('删除后将不再在通知中心显示，是否继续？', '确认删除', {
      type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消'
    })
    if (!isCurrent(generation)) return
    await deleteNotice(row.id)
    if (!isCurrent(generation)) return
    ElMessage.success('通知已删除')
    await load()
  } catch (error) {
    if (isCurrent(generation) && error !== 'cancel' && error !== 'close') {
      ElMessage.error(getApiErrorMessage(error, '删除通知失败'))
    }
  }
}
async function removeSelected() {
  const noticeIds = selected.value.map(item => item.id)
  const generation = tenantQueryContext.generation
  try {
    await ElMessageBox.confirm(`确认删除已选的 ${noticeIds.length} 条通知？`, '确认批量删除', {
      type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消'
    })
    if (!isCurrent(generation)) return
    const result = await deleteNoticeBatch(noticeIds)
    if (!isCurrent(generation)) return
    ElMessage.success(`已删除 ${result.deletedCount} 条通知`)
    await load()
  } catch (error) {
    if (isCurrent(generation) && error !== 'cancel' && error !== 'close') {
      ElMessage.error(getApiErrorMessage(error, '批量删除失败'))
    }
  }
}
function reset() { type.value = ''; status.value = 'all'; dateRange.value = [] }
watch([type, status, dateRange], () => { page.value = 1; load() })
watch(preferencesVisible, visible => { if (!visible) clearPreferences() }, { flush: 'sync' })
watch(() => tenantQueryContext.generation, () => {
  listRequest++
  rows.value = []
  selected.value = []
  total.value = 0
  loadError.value = ''
  loading.value = false
  activeNoticeId.value = null
  preferencesVisible.value = false
  preferenceWrite++
  savingPreference.value = false
  page.value = 1
  if (!tenantQueryContext.changing) void load()
}, { flush: 'sync' })
onUnmounted(() => { mounted = false })
onMounted(load)
</script>

<style scoped>
.page-stack{display:grid;gap:16px}.page-header{display:flex;align-items:center;justify-content:space-between}.page-header h2{margin:0;color:#1f2937}.page-header p,.preference-tip{margin:6px 0 0;color:#6b7280}.row-actions{display:flex;gap:6px}.channel-options{display:flex;gap:20px;align-items:center;margin:16px 0}.channel-options small{color:#6b7280}
</style>
