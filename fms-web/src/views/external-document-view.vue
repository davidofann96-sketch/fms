<template>
  <section class="external-workspace">
    <header class="workspace-header">
      <div>
        <span class="eyebrow">第三方单据台账</span>
        <h2>外部单据</h2>
        <p>按来源追踪请求、业务处理和凭证结果，接口受理与会计结果分开展示。</p>
      </div>
      <el-button @click="load">刷新</el-button>
    </header>

    <section class="status-overview" aria-label="单据状态快捷筛选">
      <button type="button" class="status-card" @click="selectRequestOutcome('ACCEPTED')">
        <span>已受理</span><strong>{{ countBy('requestOutcome', 'ACCEPTED') }}</strong>
      </button>
      <button type="button" class="status-card warning" @click="selectRequestOutcome('BUSINESS_REJECTED')">
        <span>业务拒绝</span><strong>{{ countBy('requestOutcome', 'BUSINESS_REJECTED') }}</strong>
      </button>
      <button type="button" class="status-card danger" @click="selectRequestOutcome('TECHNICAL_FAILED')">
        <span>技术失败</span><strong>{{ countBy('requestOutcome', 'TECHNICAL_FAILED') }}</strong>
      </button>
      <button type="button" class="status-card" @click="selectDocumentStatus('CHANGE_PENDING')">
        <span>变更待处理</span><strong>{{ countBy('documentStatus', 'CHANGE_PENDING') }}</strong>
      </button>
      <button type="button" class="status-card" @click="selectAccountingStatus('待复核')">
        <span>待复核凭证</span><strong>{{ countBy('accountingStatus', '待复核') }}</strong>
      </button>
    </section>

    <el-alert title="外部版本由第三方系统提交" description="同一外部单据首次提交为 V1；后续变更或撤销时按顺序递增，本系统据此防止重复、跳版和覆盖历史。" type="info" :closable="false" show-icon />

    <el-form class="filter-panel" :inline="true">
      <el-form-item label="来源系统">
        <el-select v-model="filters.source" clearable placeholder="全部来源">
          <el-option v-for="item in sources" :key="item.source" :label="`${item.systemName}（${item.source}）`" :value="item.source" />
        </el-select>
      </el-form-item>
      <el-form-item label="外部单据编号"><el-input v-model.trim="filters.sourceNo" clearable placeholder="输入完整或部分编号" /></el-form-item>
      <el-form-item label="外部版本"><el-input-number v-model="filters.currentVersion" :min="1" :controls="false" placeholder="版本" /></el-form-item>
      <el-form-item label="请求结果">
        <el-select v-model="filters.requestOutcome" clearable placeholder="全部结果">
          <el-option v-for="item in requestOutcomeOptions" :key="item.value" :label="item.label" :value="item.value" />
        </el-select>
      </el-form-item>
      <el-form-item label="单据状态">
        <el-select v-model="filters.documentStatus" clearable placeholder="全部状态">
          <el-option v-for="item in documentStatusOptions" :key="item.value" :label="item.label" :value="item.value" />
        </el-select>
      </el-form-item>
      <el-form-item label="凭证状态">
        <el-select v-model="filters.accountingStatus" clearable placeholder="全部状态">
          <el-option v-for="item in accountingStatusOptions" :key="item.value" :label="item.label" :value="item.value" />
        </el-select>
      </el-form-item>
      <el-form-item label="单据类型">
        <el-select v-model="filters.documentType" clearable filterable placeholder="全部类型">
          <el-option v-for="item in documentTypeOptions" :key="item.value" :label="item.label" :value="item.value" />
        </el-select>
      </el-form-item>
      <el-form-item label="业务日期">
        <el-date-picker v-model="filters.businessDateRange" type="daterange" value-format="YYYY-MM-DD" range-separator="至" start-placeholder="开始日期" end-placeholder="结束日期" />
      </el-form-item>
      <el-form-item label="管理方式">
        <el-select v-model="filters.managementMode" clearable placeholder="全部方式">
          <el-option label="外部管理" value="EXTERNAL_MANAGED" /><el-option label="人工接管" value="MANUAL_TAKEOVER" />
        </el-select>
      </el-form-item>
      <el-form-item label="凭证编号"><el-input v-model.trim="filters.voucherNo" clearable placeholder="内部或正式编号" /></el-form-item>
      <el-form-item><el-button type="primary" @click="load">查询</el-button><el-button @click="reset">重置</el-button></el-form-item>
    </el-form>

    <el-table v-loading="loading" :data="rows" border empty-text="暂无外部单据" @row-dblclick="openDetail">
      <el-table-column label="来源系统" min-width="150"><template #default="{ row }">{{ row.sourceName || sourceName(row.source) }}</template></el-table-column>
      <el-table-column prop="sourceNo" label="外部单据编号" min-width="170" />
      <el-table-column prop="currentVersion" label="外部版本" width="96"><template #default="{ row }">V{{ row.currentVersion }}</template></el-table-column>
      <el-table-column label="请求结果" width="170"><template #default="{ row }"><el-popover v-if="row.errorCode || row.reason" placement="top-start" width="300" trigger="click"><template #reference><el-button link type="warning">{{ requestOutcomeName(row.requestOutcome) }}</el-button></template><div class="error-detail"><p><strong>错误码：</strong>{{ row.errorCode || '-' }}</p><p><strong>失败原因：</strong>{{ row.reason || '请求未完成' }}</p></div></el-popover><el-tag v-else :type="requestTag(row.requestOutcome)">{{ requestOutcomeName(row.requestOutcome) }}</el-tag></template></el-table-column>
      <el-table-column label="单据状态" width="128"><template #default="{ row }"><el-tag effect="plain">{{ documentStatusName(row.documentStatus) }}</el-tag></template></el-table-column>
      <el-table-column label="凭证状态" width="118"><template #default="{ row }"><el-tag :type="voucherTag(row.accountingStatus)">{{ accountingStatusName(row.accountingStatus) }}</el-tag></template></el-table-column>
      <el-table-column label="单据类型" min-width="145"><template #default="{ row }">{{ documentTypeName(row.documentType) }}</template></el-table-column>
      <el-table-column prop="businessDate" label="业务日期" width="116" />
      <el-table-column label="金额" width="132" align="right"><template #default="{ row }">{{ money(row.amount) }}</template></el-table-column>
      <el-table-column label="税额" width="120" align="right"><template #default="{ row }">{{ money(row.taxAmount) }}</template></el-table-column>
      <el-table-column prop="ruleSummary" label="规则摘要" min-width="180"><template #default="{ row }">{{ row.ruleSummary || '-' }}</template></el-table-column>
      <el-table-column prop="mappingSummary" label="编码映射摘要" min-width="190"><template #default="{ row }">{{ row.mappingSummary || '-' }}</template></el-table-column>
      <el-table-column label="管理方式" width="112"><template #default="{ row }">{{ managementModeName(row.managementMode) }}</template></el-table-column>
      <el-table-column label="更新时间" width="170"><template #default="{ row }">{{ formatTime(row.changedAt) }}</template></el-table-column>
      <el-table-column label="操作" width="90" fixed="right"><template #default="{ row }"><el-button link type="primary" @click="openDetail(row)">详情</el-button></template></el-table-column>
    </el-table>

    <el-drawer v-model="detailVisible" title="外部单据详情" size="760px">
      <div v-if="detail" class="detail-stack">
        <section class="detail-card business-summary">
          <div class="detail-card-heading"><div><h3>业务摘要</h3><p>从外部来源到会计结果的当前版本概览。</p></div><el-tag :type="requestTag(detail.requestOutcome)">{{ requestOutcomeName(detail.requestOutcome) }}</el-tag></div>
          <el-descriptions :column="2" border>
            <el-descriptions-item label="来源系统">{{ detail.sourceName || sourceName(detail.source) }}</el-descriptions-item>
            <el-descriptions-item label="外部单据编号">{{ detail.sourceNo }}</el-descriptions-item>
            <el-descriptions-item label="外部版本">V{{ detail.currentVersion }}</el-descriptions-item>
            <el-descriptions-item label="单据类型">{{ documentTypeName(detail.documentType) }}</el-descriptions-item>
            <el-descriptions-item label="单据状态">{{ documentStatusName(detail.documentStatus) }}</el-descriptions-item>
            <el-descriptions-item label="凭证状态">{{ accountingStatusName(detail.accountingStatus) }}</el-descriptions-item>
            <el-descriptions-item label="业务日期">{{ detail.businessDate || '-' }}</el-descriptions-item>
            <el-descriptions-item label="管理方式">{{ managementModeName(detail.managementMode) }}</el-descriptions-item>
            <el-descriptions-item label="金额">{{ money(detail.amount) }}</el-descriptions-item>
            <el-descriptions-item label="税额">{{ money(detail.taxAmount) }}</el-descriptions-item>
          </el-descriptions>
          <el-collapse v-if="detail.errorCode || detail.reason" class="error-collapse"><el-collapse-item name="error" title="查看错误码和原因"><div class="error-detail"><p><strong>错误码：</strong>{{ detail.errorCode || '-' }}</p><p><strong>失败原因：</strong>{{ detail.reason || '请求未完成' }}</p></div></el-collapse-item></el-collapse>
        </section>

        <section class="detail-card">
          <h3>状态时间线</h3>
          <el-timeline>
            <el-timeline-item v-for="item in statusTimeline(detail)" :key="item.key" :timestamp="formatTime(item.occurredAt)" :type="item.type">
              <strong>{{ item.title }}</strong><p class="timeline-description">{{ item.description }}</p>
            </el-timeline-item>
          </el-timeline>
        </section>
        <section class="detail-card"><div class="detail-card-heading"><h3>规则摘要</h3><el-tag effect="plain">只读快照</el-tag></div><dl class="summary-list"><div><dt>规则版本</dt><dd>{{ ruleSummary(detail.ruleSnapshot).version }}</dd></div><div><dt>规则编号</dt><dd>{{ ruleSummary(detail.ruleSnapshot).stableRuleId }}</dd></div><div><dt>生效区间</dt><dd>{{ ruleSummary(detail.ruleSnapshot).effectiveRange }}</dd></div><div><dt>匹配条件</dt><dd>{{ ruleSummary(detail.ruleSnapshot).conditions }}</dd></div><div><dt>分录配置</dt><dd>{{ ruleSummary(detail.ruleSnapshot).entries }}</dd></div></dl></section>
        <section class="detail-card"><div class="detail-card-heading"><h3>编码映射摘要</h3><el-tag effect="plain">版本固化</el-tag></div><p class="business-copy">{{ mappingSummary(detail.mappingSnapshot) }}</p></section>
        <section class="detail-card"><h3>附件</h3><el-table :data="detail.attachments || []" size="small" empty-text="无附件"><el-table-column prop="fileName" label="文件名" /><el-table-column label="状态" width="120"><template #default="{ row }">{{ attachmentStatusName(row.status) }}</template></el-table-column><el-table-column prop="attachmentId" label="附件编号" min-width="160" /></el-table></section>
        <section class="detail-card"><h3>凭证血缘</h3><el-timeline v-if="detail.voucherChain?.length"><el-timeline-item v-for="link in detail.voucherChain" :key="`${link.voucherId}-${link.linkType}`" :timestamp="formatTime(link.createdAt)"><strong>V{{ link.sourceVersion }}</strong> · 凭证 #{{ link.voucherId }} · {{ linkTypeName(link.linkType) }}</el-timeline-item></el-timeline><el-empty v-else description="尚未生成凭证" :image-size="56" /></section>
        <section class="detail-card"><h3>处理历史</h3><el-table :data="detail.history || []" size="small" empty-text="暂无处理历史"><el-table-column prop="requestId" label="请求号" min-width="150" /><el-table-column label="动作" width="100"><template #default="{ row }">{{ actionName(row.action) }}</template></el-table-column><el-table-column label="结果" width="120"><template #default="{ row }">{{ requestOutcomeName(row.outcome) }}</template></el-table-column><el-table-column label="时间" width="170"><template #default="{ row }">{{ formatTime(row.occurredAt) }}</template></el-table-column></el-table></section>

        <el-collapse class="technical-snapshots"><el-collapse-item name="technical" title="技术快照"><p class="technical-help">仅用于排查接口问题，已由服务端脱敏；不会作为业务操作入口。</p><div class="snapshot-grid"><div><span>标准化载荷</span><pre class="technical-pre">{{ pretty(detail.normalizedPayload) }}</pre></div><div><span>规则快照</span><pre class="technical-pre">{{ pretty(detail.ruleSnapshot) }}</pre></div><div><span>科目快照</span><pre class="technical-pre">{{ pretty(detail.subjectSnapshot) }}</pre></div><div><span>映射快照</span><pre class="technical-pre">{{ pretty(detail.mappingSnapshot) }}</pre></div></div></el-collapse-item></el-collapse>
      </div>
    </el-drawer>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ExternalCodeMappingSourceOption, ExternalDocumentDetailRecord, ExternalDocumentFilterOptionsRecord, ExternalDocumentSummaryRecord, getApiErrorMessage, getExternalDocumentDetail, getExternalDocumentFilterOptions, listExternalDocuments } from '../api/p1'

const route = useRoute()
const rows = ref<ExternalDocumentSummaryRecord[]>([])
const sources = ref<ExternalCodeMappingSourceOption[]>([])
const documentTypes = ref<ExternalDocumentFilterOptionsRecord['documentTypes']>([])
const detail = ref<ExternalDocumentDetailRecord | null>(null)
const detailVisible = ref(false)
const loading = ref(false)
const filters = reactive({
  source: '', sourceNo: '', currentVersion: undefined as number | undefined, requestOutcome: '', documentStatus: '',
  accountingStatus: '', documentType: '', businessDateRange: [] as string[], managementMode: '', voucherNo: ''
})

const requestOutcomeOptions = [
  { value: 'ACCEPTED', label: '已受理' },
  { value: 'BUSINESS_REJECTED', label: '业务拒绝' },
  { value: 'TECHNICAL_FAILED', label: '技术失败' }
]
const documentStatusOptions = [
  { value: 'ACTIVE', label: '生效' }, { value: 'CHANGE_PENDING', label: '变更待处理' }, { value: 'CANCEL_PENDING', label: '撤销待处理' },
  { value: 'CANCELLED', label: '已撤销' }, { value: 'MANUAL_CONFLICT', label: '人工修改冲突' }, { value: 'MANUAL_TAKEOVER', label: '人工接管' }
]
const accountingStatusOptions = [
  { value: '待复核', label: '待复核' }, { value: '草稿', label: '草稿' }, { value: '已复核', label: '已复核' },
  { value: '已记账', label: '已记账' }, { value: '已红冲', label: '已红冲' }, { value: '已作废', label: '已作废' },
  { value: '仅业务参考', label: '仅业务参考' }
]
const standardDocumentTypes: Record<string, string> = {
  PURCHASE_IN: '采购入库', PURCHASE_RETURN: '采购退货', SALE_OUT: '销售出库', SALE_RETURN: '销售退货', RECEIPT: '收款到账',
  PAYMENT: '付款支出', EXPENSE: '费用类单据', OTHER_INCOME: '其他收入', OTHER_EXPENSE: '其他支出', TRANSFER: '内部转账',
  GENERAL_JOURNAL: '总账分录', INVENTORY_OTHER_RECEIPT: '库存其他入库', INVENTORY_OTHER_ISSUE: '库存其他出库',
  CUSTOMER_REFUND: '客户退款', SUPPLIER_REFUND: '供应商退款', INVENTORY_TRANSFER: '库存调拨',
  PURCHASE_INVOICE: '采购发票', SALES_INVOICE: '销售发票', PURCHASE_CREDIT_NOTE: '采购贷项通知',
  SALES_CREDIT_NOTE: '销售贷项通知'
}
const documentTypeOptions = computed(() => documentTypes.value.map((item) => ({ value: item.code, label: `${item.name}（${item.code}）` })))

const sourceName = (source: string) => sources.value.find((item) => item.source === source)?.systemName || source || '-'
const documentTypeName = (value: string) => documentTypes.value.find((item) => item.code === value)?.name || standardDocumentTypes[value] || (value ? `自定义类型（${value}）` : '-')
const requestOutcomeName = (value: string) => ({ ACCEPTED: '已受理', BUSINESS_REJECTED: '业务拒绝', TECHNICAL_FAILED: '技术失败' }[value] || '未完成')
const documentStatusName = (value: string) => documentStatusOptions.find((item) => item.value === value)?.label || '未形成'
const accountingStatusName = (value: string) => ({ '待复核': '待复核', '草稿': '草稿', '已复核': '已复核', '已记账': '已记账', '已红冲': '已红冲', '已作废': '已作废', '仅业务参考': '仅业务参考' }[value] || '未生成')
const managementModeName = (value: string) => value === 'MANUAL_TAKEOVER' ? '人工接管' : value === 'EXTERNAL_MANAGED' ? '外部管理' : '未形成'
const attachmentStatusName = (value: string) => ({ UPLOADING: '上传中', SCANNING: '扫描中', AVAILABLE: '可用', QUARANTINED: '已隔离', LINKED: '已关联' }[value] || '未知状态')
const actionName = (value: string) => ({ create: '新建', update: '更新', cancel: '撤销' }[value] || value || '-')
const linkTypeName = (value: string) => ({ ORIGINAL: '原始凭证', REVERSAL: '红冲凭证', REPLACEMENT: '新版凭证', RESTORE_REV: '恢复前红冲凭证', RESTORE_NEW: '按快照重建凭证', CURRENT: '当前凭证', REVERSED: '红冲凭证' }[value] || '关联凭证')
const requestTag = (value: string) => value === 'ACCEPTED' ? 'success' : value === 'BUSINESS_REJECTED' ? 'warning' : 'danger'
const voucherTag = (value: string) => value === '已记账' ? 'success' : value === '待复核' ? 'warning' : 'info'
const money = (value?: number) => new Intl.NumberFormat('zh-CN', { style: 'currency', currency: 'CNY' }).format(value || 0)
const formatTime = (value: string) => value ? value.replace('T', ' ').slice(0, 19) : '-'
const pretty = (value: unknown) => JSON.stringify(value || {}, null, 2)
function statusTimeline(value: ExternalDocumentDetailRecord) {
  const requests = (value.history || []).map((item, index) => ({
    key: `request-${item.requestId}-${index}`,
    occurredAt: item.occurredAt,
    title: `${actionName(item.action)}请求${requestOutcomeName(item.outcome)}`,
    description: `请求号 ${item.requestId}`,
    type: item.outcome === 'ACCEPTED' ? 'success' : item.outcome === 'BUSINESS_REJECTED' ? 'warning' : 'danger'
  }))
  const vouchers = (value.voucherChain || []).map((item, index) => ({
    key: `voucher-${item.voucherId}-${item.linkType}-${index}`,
    occurredAt: item.createdAt,
    title: linkTypeName(item.linkType),
    description: `外部版本 V${item.sourceVersion} · 凭证 #${item.voucherId}`,
    type: item.linkType === 'REVERSAL' || item.linkType === 'REVERSED' || item.linkType === 'RESTORE_REV' ? 'warning' : 'primary'
  }))
  const current = {
    key: 'current-state',
    occurredAt: value.changedAt,
    title: '当前状态',
    description: `${documentStatusName(value.documentStatus)} · ${accountingStatusName(value.accountingStatus)} · ${managementModeName(value.managementMode)}`,
    type: value.documentStatus === 'CANCELLED' ? 'info' : value.documentStatus === 'MANUAL_CONFLICT' ? 'danger' : 'success'
  }
  return [...requests, ...vouchers, current].sort((left, right) => String(left.occurredAt || '').localeCompare(String(right.occurredAt || '')))
}

function asObject(value: unknown): Record<string, unknown> { return value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : {} }
function ruleSummary(value: unknown) {
  const source = asObject(value)
  const version = source.version ?? source.ruleVersion ?? source.versionId
  const stableRuleId = source.stableRuleId ?? source.ruleId
  const from = source.effectiveFrom ?? source.effective_from
  const to = source.effectiveTo ?? source.effective_to
  const conditions = Array.isArray(source.conditions) ? `${source.conditions.length} 项条件` : '按当前规则匹配'
  const entries = Array.isArray(source.entries) ? `${source.entries.length} 条分录` : '已固化执行分录'
  return { version: version ? `V${String(version)}` : '当前版本快照', stableRuleId: stableRuleId ? `规则 ${String(stableRuleId)}` : '规则编号随快照留存', effectiveRange: from ? `${String(from)} ～ ${to || '长期'}` : '按业务日期匹配', conditions, entries }
}
function mappingSummary(value: unknown) {
  const source = asObject(value)
  const mappings = Array.isArray(source.mappings) ? source.mappings : Array.isArray(value) ? value : []
  if (mappings.length) return `本版本固化 ${mappings.length} 条编码映射，后续映射变更不会覆盖本凭证。`
  if (Object.keys(source).length) return '已保存外部编码与本企业辅助核算值的对应快照，历史凭证不随配置变化。'
  return '本版本未产生编码映射，或映射摘要不可用。'
}
function countBy(field: 'requestOutcome' | 'documentStatus' | 'accountingStatus', value: string) { return rows.value.filter((row) => row[field] === value).length }
function selectRequestOutcome(value: string) { Object.assign(filters, { requestOutcome: value, documentStatus: '', accountingStatus: '' }); void load() }
function selectDocumentStatus(value: string) { Object.assign(filters, { requestOutcome: '', documentStatus: value, accountingStatus: '' }); void load() }
function selectAccountingStatus(value: string) { Object.assign(filters, { requestOutcome: '', documentStatus: '', accountingStatus: value }); void load() }

async function load() {
  loading.value = true
  try {
    rows.value = await listExternalDocuments({
      source: filters.source || undefined, sourceNo: filters.sourceNo || undefined, currentVersion: filters.currentVersion,
      requestOutcome: filters.requestOutcome || undefined, documentStatus: filters.documentStatus || undefined,
      accountingStatus: filters.accountingStatus || undefined, documentType: filters.documentType || undefined,
      businessDateFrom: filters.businessDateRange[0] || undefined, businessDateTo: filters.businessDateRange[1] || undefined,
      managementMode: filters.managementMode || undefined, voucherNo: filters.voucherNo || undefined
    })
  } catch (error) { ElMessage.error(getApiErrorMessage(error, '外部单据加载失败')) } finally { loading.value = false }
}
async function openDetail(row: ExternalDocumentSummaryRecord) {
  try { detail.value = await getExternalDocumentDetail(row.documentId); detailVisible.value = true }
  catch (error) { ElMessage.error(getApiErrorMessage(error, '外部单据详情加载失败')) }
}
function reset() { Object.assign(filters, { source: '', sourceNo: '', currentVersion: undefined, requestOutcome: '', documentStatus: '', accountingStatus: '', documentType: '', businessDateRange: [], managementMode: '', voucherNo: '' }); void load() }
function applyRouteFilters() {
  const source = route.query.source
  const sourceNo = route.query.sourceNo
  if (typeof source === 'string') filters.source = source
  if (typeof sourceNo === 'string') filters.sourceNo = sourceNo
}
onMounted(async () => {
  applyRouteFilters()
  const [optionsResult] = await Promise.allSettled([getExternalDocumentFilterOptions()])
  if (optionsResult.status === 'fulfilled') {
    sources.value = optionsResult.value.sources
    documentTypes.value = optionsResult.value.documentTypes
  }
  await load()
})
</script>

<style scoped>
.external-workspace{display:grid;gap:16px}.workspace-header{display:flex;align-items:flex-start;justify-content:space-between;padding:4px 2px}.workspace-header h2{margin:3px 0 0;color:#17233c;font-size:25px}.workspace-header p{margin:7px 0 0;color:#667085}.eyebrow{font-size:11px;letter-spacing:.16em;color:#3f6f70;font-weight:700}.filter-panel{padding:14px 16px 0;border:1px solid #e1e8ec;border-radius:10px;background:linear-gradient(135deg,#fbfcfd,#f4f8f7)}.status-overview{display:grid;grid-template-columns:repeat(5,minmax(130px,1fr));gap:10px}.status-card{display:flex;align-items:center;justify-content:space-between;padding:13px 15px;border:1px solid #dce6e6;border-radius:10px;background:#fff;color:#344054;cursor:pointer;text-align:left}.status-card:hover{border-color:#6e9b99;box-shadow:0 3px 12px #1b4d4c14}.status-card span{font-size:13px}.status-card strong{font-size:22px;color:#276b67}.status-card.warning strong{color:#b7791f}.status-card.danger strong{color:#c24146}.detail-stack{display:grid;gap:14px}.detail-card{border:1px solid #e5e9ef;border-radius:10px;padding:16px;background:#fff}.detail-card h3{margin:0 0 12px;color:#263652;font-size:15px}.detail-card-heading{display:flex;align-items:flex-start;justify-content:space-between;gap:12px}.detail-card-heading p{margin:4px 0 0;color:#667085;font-size:12px}.timeline-description{margin:4px 0 0;color:#667085}.summary-list{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:10px;margin:0}.summary-list div{padding:10px 12px;border-radius:8px;background:#f7faf9}.summary-list dt{font-size:12px;color:#667085}.summary-list dd{margin:4px 0 0;color:#263652;font-weight:600}.business-copy{margin:0;line-height:1.7;color:#475467}.error-collapse{margin-top:14px}.error-detail{display:grid;gap:4px;line-height:1.6;color:#475467}.error-detail p{margin:0}.snapshot-grid{display:grid;grid-template-columns:1fr 1fr;gap:10px}.snapshot-grid span{display:block;margin-bottom:6px;color:#68768d;font-size:12px}.technical-snapshots{border:1px solid #e5e9ef;border-radius:10px;padding:0 14px;background:#fafbfc}.technical-help{margin:0 0 12px;color:#667085;font-size:12px}.technical-pre{max-height:220px;margin:0;padding:12px;overflow:auto;border-radius:8px;background:#162235;color:#d8e6e4;font-size:12px;white-space:pre-wrap;word-break:break-word}
</style>
