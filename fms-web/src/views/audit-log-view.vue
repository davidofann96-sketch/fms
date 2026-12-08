<template>
  <section class="page-stack">
    <div class="page-header"><div><h2>审计日志</h2><p>查看当前企业的关键写操作记录；归档记录可按时间范围查询。</p></div><div class="row-actions"><el-button :disabled="loading" @click="load(page)">刷新</el-button></div></div>
    <el-form class="filter-bar" :inline="true">
      <el-form-item label="北京时间"><el-date-picker v-model="dateRange" type="datetimerange" value-format="YYYY-MM-DDTHH:mm:ss" /></el-form-item>
      <el-form-item label="操作人编号"><el-input v-model="filters.userId" clearable /></el-form-item><el-form-item label="模块"><el-input v-model="filters.module" clearable placeholder="模块名称" /></el-form-item>
      <el-form-item label="操作类型"><el-input v-model="filters.action" clearable /></el-form-item><el-form-item label="关键词"><el-input v-model="filters.keyword" clearable /></el-form-item>
      <el-form-item v-if="ipFilterAllowed" label="完整 IP"><el-input v-model="filters.ip" clearable /></el-form-item>
      <el-form-item><el-button @click="reset">重置</el-button><el-button type="primary" @click="search">查询</el-button></el-form-item>
    </el-form>
    <el-table v-loading="loading" :data="rows" border :empty-text="listError || '暂无审计日志'">
      <el-table-column label="时间" width="180"><template #default="{ row }">{{ formatTime(row.occurredAt) }}</template></el-table-column>
      <el-table-column label="操作人" width="130"><template #default="{ row }">{{ row.actorDisplay ?? '-' }}</template></el-table-column><el-table-column label="模块" width="140"><template #default="{ row }">{{ row.moduleName || row.moduleCode || '-' }}</template></el-table-column>
      <el-table-column label="操作类型" width="170"><template #default="{ row }">{{ row.actionName || row.actionCode }}</template></el-table-column><el-table-column label="操作对象" min-width="180"><template #default="{ row }"><el-button link type="primary" @click="openDetail(row.eventRef)">{{ row.targetSummary || '查看详情' }}</el-button></template></el-table-column>
      <el-table-column v-if="ipFilterAllowed" label="IP" width="150"><template #default="{ row }">{{ row.ip ?? '-' }}</template></el-table-column>
    </el-table>
    <div v-if="total !== null" class="row-actions">
      <span>共 {{ total }} 条</span>
      <el-button :disabled="loading || page <= 1" @click="load(page - 1)">上一页</el-button>
      <el-button :disabled="loading || !hasNextPage" @click="load(page + 1)">下一页</el-button>
    </div>
    <el-drawer v-model="detailVisible" title="审计日志详情" size="560px" @close="closeDetail">
      <p v-if="detailError" role="alert">{{ detailError }}</p>
      <p v-else-if="!detail" role="status">正在读取审计详情</p>
      <template v-else>
        <el-descriptions :column="1" border>
          <el-descriptions-item label="时间">{{ formatTime(detail.occurredAt) }}</el-descriptions-item>
          <el-descriptions-item label="操作人">{{ detail.actorDisplay ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="模块">{{ detail.moduleName || detail.moduleCode || '-' }}</el-descriptions-item>
          <el-descriptions-item label="操作类型">{{ detail.actionName || detail.actionCode }}</el-descriptions-item>
          <el-descriptions-item label="操作对象">{{ detail.targetSummary ?? '-' }}</el-descriptions-item>
          <el-descriptions-item v-for="item in detailFacts" :key="item.label" :label="item.label">
            <span class="audit-value">{{ item.value }}</span>
          </el-descriptions-item>
        </el-descriptions>
        <p v-if="beforeState !== null">变更前：{{ beforeState }}</p>
        <p v-if="afterState !== null">变更后：{{ afterState }}</p>
        <el-table v-if="fieldComparison.length" :data="fieldComparison" row-key="key" border class="audit-comparison">
          <el-table-column prop="label" label="字段" min-width="120" />
          <el-table-column prop="before" label="变更前" min-width="160">
            <template #default="{ row }"><span class="audit-value">{{ row.before }}</span></template>
          </el-table-column>
          <el-table-column prop="after" label="变更后" min-width="160">
            <template #default="{ row }"><span class="audit-value">{{ row.after }}</span></template>
          </el-table-column>
        </el-table>
        <p v-else-if="beforeState === null && afterState === null">无可展示的字段变化</p>
      </template>
    </el-drawer>
  </section>
</template>
<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { getApiErrorMessage, getAuditEventDetail, getAuditLogPage, type AuditLogDetail, type AuditLogPageQuery, type AuditLogPageRecord } from '../api/p1'
import { tenantQueryContext } from '../utils/tenant-query-context'

const rows = ref<AuditLogPageRecord[]>([])
const detail = ref<AuditLogDetail | null>(null)
const detailVisible = ref(false)
const loading = ref(false)
const listError = ref('')
const detailError = ref('')
const dateRange = ref<string[] | null>(null)
const ipFilterAllowed = ref(false)
const total = ref<string | null>(null)
const page = ref(1)
const pageSize = 20
const hasNextPage = computed(() => total.value !== null && BigInt(page.value) * BigInt(pageSize) < BigInt(total.value))
let listRequest = 0
let detailRequest = 0
type Snapshot = { fields?: Record<string, Record<string, unknown>>; fieldLabels?: Record<string, Record<string, string>> }
const resourceLabels: Record<string, string> = { voucher: '凭证', voucher_entry: '凭证分录', voucher_entry_template: '凭证模板', voucher_entry_template_line: '模板分录' }
function valueText(value: unknown): string {
  if (value === null) return '空值'
  if (value === '') return '空字符串'
  if (typeof value === 'boolean') return value ? '是' : '否'
  if (Array.isArray(value)) {
    if (!value.length) return '空列表'
    return value.map(item => {
      if (item && typeof item === 'object' && 'ordinal' in item && 'present' in item) {
        const row = item as { ordinal: unknown; present: unknown; value?: unknown }
        return '第' + String(row.ordinal) + '行：' + (row.present === true ? valueText(row.value) : '未记录')
      }
      return valueText(item)
    }).join('；')
  }
  if (value && typeof value === 'object') {
    const item = value as Record<string, unknown>
    if ('dimCode' in item && 'valueCode' in item) {
      return String(item.dimName ?? item.dimCode ?? '') + '：' + String(item.valueName ?? item.valueCode ?? '')
    }
    return JSON.stringify(value) ?? ''
  }
  return value === undefined ? '未记录' : String(value)
}
function snapshotState(value: Record<string, unknown> | null | undefined) {
  if (value === undefined) return '未记录'
  if (value === null) return '空值'
  return Object.keys(value).length === 0 ? '空对象' : null
}
const beforeState = computed(() => snapshotState(detail.value?.before))
const afterState = computed(() => snapshotState(detail.value?.after))
const actorKindLabels = new Map([['USER', '用户'], ['SYSTEM', '系统'], ['SYSTEM_TASK', '系统任务']])
const detailFacts = computed(() => {
  const event = detail.value
  if (!event) return []
  const values: [string, unknown][] = [
    ['企业', event.tenantName],
    ['来源企业', event.crossTenant ? event.sourceTenantCode : undefined],
    ['IP 地址', event.ip],
    ['操作主体类型', actorKindLabels.get(event.actorKind ?? '') ?? event.actorKind],
    ['操作主体编号', event.actorId],
    ['原发起主体', event.initiatorRef],
    ['实际执行主体', event.executorRef],
    ['对象类型', event.targetType],
    ['对象编号', event.targetCode],
    ['业务编号', event.businessNo],
    ['请求引用', event.requestRef],
    ['结果引用', event.resultRef],
    ['归档批次', event.archiveBatchId],
    ['审计结构版本', event.eventSchemaVersion]
  ]
  return values.filter(([, value]) => value !== undefined).map(([label, value]) => ({ label, value: valueText(value) }))
})
const voucherDifferences = computed(() => {
  if (!detail.value || detail.value.moduleCode !== '07') return []
  const before: Snapshot = detail.value.before ?? {}
  const after: Snapshot = detail.value.after ?? {}
  const resources = new Set([...Object.keys(before.fields || {}), ...Object.keys(after.fields || {})])
  const result: { key: string; label: string; before: string; after: string }[] = []
  for (const resource of resources) {
    const left = before.fields?.[resource] || {}; const right = after.fields?.[resource] || {}
    const fields = new Set([...Object.keys(left), ...Object.keys(right)])
    for (const field of fields) {
      const label = before.fieldLabels?.[resource]?.[field] || after.fieldLabels?.[resource]?.[field]
      if (!label || !resourceLabels[resource]) continue
      result.push({ key: resource + ':' + field, label: resourceLabels[resource] + ' · ' + label,
        before: Object.prototype.hasOwnProperty.call(left, field) ? valueText(left[field]) : '未记录',
        after: Object.prototype.hasOwnProperty.call(right, field) ? valueText(right[field]) : '未记录' })
    }
  }
  return result
})
const fieldComparison = computed(() => {
  const event = detail.value
  if (!event) return []
  if (event.moduleCode === '07' && (event.before?.fields || event.after?.fields)) return voucherDifferences.value
  const before = event.before ?? {}
  const after = event.after ?? {}
  const keys = new Set([...Object.keys(before), ...Object.keys(after)])
  return Array.from(keys, key => ({
    key,
    label: event.fieldLabels && Object.prototype.hasOwnProperty.call(event.fieldLabels, key)
      ? event.fieldLabels[key] : key,
    before: Object.prototype.hasOwnProperty.call(before, key) ? valueText(before[key]) : '未记录',
    after: Object.prototype.hasOwnProperty.call(after, key) ? valueText(after[key]) : '未记录'
  }))
})
const filters = reactive({ userId: '', module: '', action: '', ip: '', keyword: '' })
let appliedFilters: Omit<AuditLogPageQuery, 'page' | 'pageSize'> = {}
const formatTime = (value: string) => new Date(value).toLocaleString('zh-CN', {
  timeZone: 'Asia/Shanghai', hourCycle: 'h23'
})

function search() {
  appliedFilters = {
    from: dateRange.value?.[0] ? dateRange.value[0] + '+08:00' : undefined,
    to: dateRange.value?.[1] ? dateRange.value[1] + '+08:00' : undefined,
    userId: filters.userId.trim() || undefined,
    module: filters.module.trim() || undefined,
    action: filters.action.trim() || undefined,
    ip: ipFilterAllowed.value ? filters.ip || undefined : undefined,
    keyword: filters.keyword.trim() || undefined
  }
  void load(1)
}

async function load(nextPage: number) {
  const request = ++listRequest
  loading.value = true
  rows.value = []
  total.value = null
  listError.value = ''
  try {
    const result = await getAuditLogPage({ ...appliedFilters, page: nextPage, pageSize })
    if (request !== listRequest) return
    ipFilterAllowed.value = result.ipFilterAllowed === true
    if (!ipFilterAllowed.value) filters.ip = ''
    if (!result.complete) {
      listError.value = '审计记录暂不完整'
      return
    }
    rows.value = result.records
    total.value = result.total
    page.value = result.page
  } catch (error) {
    if (request === listRequest) {
      ipFilterAllowed.value = false
      filters.ip = ''
      listError.value = getApiErrorMessage(error, '审计日志暂时无法读取')
    }
  } finally {
    if (request === listRequest) loading.value = false
  }
}

async function openDetail(eventRef: string) {
  const request = ++detailRequest
  detail.value = null
  detailError.value = ''
  detailVisible.value = true
  try {
    const result = await getAuditEventDetail(eventRef)
    if (request !== detailRequest) return
    if (result.eventRef !== eventRef) throw new Error('审计事件引用不一致')
    detail.value = result
  } catch (error) {
    if (request === detailRequest) detailError.value = getApiErrorMessage(error, '审计日志详情暂时无法读取')
  }
}

function closeDetail() {
  detailRequest++
  detailVisible.value = false
  detail.value = null
  detailError.value = ''
}

function reset() {
  dateRange.value = null
  Object.assign(filters, { userId: '', module: '', action: '', ip: '', keyword: '' })
  search()
}

watch(() => tenantQueryContext.generation, () => {
  closeDetail()
  ipFilterAllowed.value = false
  if (tenantQueryContext.changing) {
    listRequest++
    rows.value = []
    total.value = null
    listError.value = ''
    loading.value = false
    return
  }
  reset()
}, { flush: 'sync' })
onMounted(() => { void load(1) })
onUnmounted(() => { listRequest++; detailRequest++ })
</script>
<style scoped>.page-stack{display:grid;gap:16px}.page-header{display:flex;justify-content:space-between;align-items:center}.page-header h2{margin:0;color:#1f2937}.page-header p{margin:6px 0 0;color:#6b7280}.row-actions{display:flex;gap:8px}.audit-comparison{margin-top:12px}.audit-value{white-space:pre-wrap;overflow-wrap:anywhere}</style>
