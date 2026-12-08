<template>
  <section class="page-stack financial-report-page">
    <div class="page-header">
      <div>
        <h2>{{ pageTitle }}</h2>
        <p>按会计期间查看试算报表；正式报表在结账成功后生成，并支持复核、锁定、解锁和作废。</p>
      </div>
      <div class="header-actions">
        <el-button v-if="hasPermission('report:formal_import')" @click="openImportDialog">导入报表</el-button>
        <el-button
          v-if="hasPermission('report:formal_export') || hasPermission('report:trial_export')"
          :disabled="selectedEntries.length === 0"
          @click="batchExport">批量导出</el-button>
        <el-button
          v-if="hasPermission('report:formal_print') || hasPermission('report:trial_print')"
          :disabled="selectedEntries.length === 0"
          @click="batchPrint">批量打印</el-button>
        <el-button v-if="hasPermission('report:formal_generate')" type="primary" @click="openGenerateDialog">生成正式报表</el-button>
        <el-button @click="loadData">刷新</el-button>
      </div>
    </div>

    <el-alert
      v-if="apiError"
      class="page-alert"
      type="error"
      show-icon
      :closable="false"
      :title="apiError"
    />

    <el-form class="filter-bar report-filter" :inline="true" :model="filters">
      <el-form-item label="年度">
        <el-select v-model="filters.year" class="filter-select">
          <el-option v-for="year in yearOptions" :key="year" :label="`${year}年`" :value="year" />
        </el-select>
      </el-form-item>
      <el-form-item label="报表类型">
        <el-select v-model="filters.periodTypes" class="multi-filter-select" multiple collapse-tags collapse-tags-tooltip @change="onPeriodTypesChange">
          <el-option label="全选" value="ALL" />
          <el-option label="月报" value="MONTH" />
          <el-option label="季报" value="QUARTER" />
          <el-option label="中报" value="HALF_YEAR" />
          <el-option label="年报" value="YEAR" />
        </el-select>
      </el-form-item>
      <el-form-item label="期间选择">
        <el-select v-model="filters.months" class="multi-filter-select" multiple collapse-tags collapse-tags-tooltip @change="onMonthsChange">
          <el-option label="全选" value="ALL" />
          <el-option v-for="period in periodOptions" :key="period.value" :label="period.label" :value="period.value" />
        </el-select>
      </el-form-item>
      <el-form-item label="企业模板">
        <el-select v-model="filters.templateCode" class="template-select" placeholder="默认启用模板">
          <el-option label="默认启用模板（按会计准则匹配）" value="" />
          <el-option
            v-for="template in templateOptions"
            :key="template.templateCode"
            :label="`${template.templateName}（${template.templateCode}）`"
            :value="template.templateCode"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="状态">
        <el-select v-model="filters.statuses" class="multi-filter-select" multiple collapse-tags collapse-tags-tooltip @change="onStatusesChange">
          <el-option label="全选" value="ALL" />
          <el-option v-for="status in reportStatusValues" :key="status" :label="status" :value="status" />
        </el-select>
      </el-form-item>
      <el-form-item class="filter-actions">
        <el-button @click="resetFilters">重置</el-button>
        <el-button type="primary" @click="loadData">查询</el-button>
      </el-form-item>
    </el-form>

    <el-alert
      v-if="report && !report.validation.balanced"
      class="page-alert"
      type="warning"
      show-icon
      :closable="false"
      :title="report.validation.blockingItems.join('；')"
    />

    <el-alert
      v-if="report && report.validation.reminders.length"
      class="page-alert"
      type="info"
      show-icon
      :closable="false"
      :title="report.validation.reminders.join('；')"
    />

    <el-dialog v-model="reportDialogVisible" width="1120px" :show-close="false" class="financial-report-dialog" destroy-on-close>
      <section v-if="report" class="financial-report-paper">
        <h3>{{ report.reportType }}</h3>
        <div class="report-paper-meta"><span>企业名称：{{ tenantName }}</span><span>{{ report.year }}年 {{ currentPeriodLabel }}</span><span>单位：元</span></div>
        <div class="formal-report-scroll">
          <table class="formal-report-table">
            <colgroup><col v-for="(width, index) in reportLayout.columnWidths" :key="index" :style="{ width: `${width}%` }" /></colgroup>
            <thead><tr><th v-for="(header, index) in reportLayout.headers" :key="`${header}-${index}`">{{ header }}</th></tr></thead>
            <tbody>
              <tr v-for="(layoutRow, rowIndex) in reportLayout.rows" :key="rowIndex">
                <td v-for="(cell, cellIndex) in layoutRow" :key="cellIndex" :class="{ 'is-money': cell.money }">
                  <template v-if="cell.money && cell.itemKey && canEditCashFlow(cell.itemKey) && cell.amountRole === 'period'">
                    <div class="cash-flow-amount">
                      <span>{{ reportCellValue(cell) }}</span>
                      <div class="amount-edit"><span class="manual-amount-label">人工补录</span><el-input v-model="manualAmounts[cell.itemKey]" class="amount-input" inputmode="decimal" @focus="selectAmountText" /><el-button size="small" type="primary" @click="saveManualAmount(cell.itemKey)">保存</el-button></div>
                    </div>
                  </template>
                  <span v-else :class="{ 'is-bold': cell.bold }" :style="{ paddingLeft: `${(cell.indentLevel || 0) * 18}px` }">{{ cell.money ? reportCellValue(cell) : cell.text }}</span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <div class="report-signatures"><span>制表人：{{ report.preparedBy || currentOperator }}</span><span>审核人：{{ report.reviewedBy || '' }}</span><span class="signature-reserved">企业负责人：</span></div>
      </section>
      <template #footer><el-button type="primary" @click="reportDialogVisible = false">关闭</el-button></template>
    </el-dialog>

    <section class="section-block">
      <div class="section-heading">
        <div><h3>报表列表</h3><span>{{ canShowTrial ? '第一行为实时试算，正式报表为不可被后续业务数据改写的历史快照' : '当前展示所选范围内全部正式报表；选择单一报表期间和期间后可查看实时试算' }}</span></div>
      </div>
      <el-table ref="reportTableRef" :data="visibleReportEntries" border :row-key="reportRowKey" empty-text="暂无报表" @selection-change="selectedEntries = $event">
        <el-table-column type="selection" width="48" />
        <el-table-column label="类别" width="100">
          <template #default="{ row }"><el-tag :type="row.status === '试算' ? 'warning' : 'success'">{{ row.status === '试算' ? '实时试算' : '正式' }}</el-tag></template>
        </el-table-column>
        <el-table-column label="报表名称" min-width="180">
          <template #default="{ row }">{{ reportName(row) }}</template>
        </el-table-column>
        <el-table-column prop="status" label="状态" width="110" />
        <el-table-column label="使用模板" min-width="190">
          <template #default="{ row }">{{ row.templateName || '-' }}<br><span class="secondary-text">{{ row.templateCode || '-' }}</span></template>
        </el-table-column>
        <el-table-column label="期间" width="140">
          <template #default="{ row }">{{ row.periodLabel || `${row.month}月` }}</template>
        </el-table-column>
        <el-table-column label="项目数" width="90" align="right">
          <template #default="{ row }">{{ row.rows.length }}</template>
        </el-table-column>
        <el-table-column label="勾稽" width="100">
          <template #default="{ row }">{{ row.validation.balanced ? '通过' : '未通过' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="420" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button v-if="canViewEntry(row)" size="small" @click="useSnapshot(row)">查看</el-button>
              <el-button v-if="canExportEntry(row)" size="small" @click="exportEntry(row, 'xlsx')">导出</el-button>
              <el-button v-if="canPrintEntry(row)" size="small" @click="printEntry(row)">打印</el-button>
              <el-button v-if="row.status !== '试算' && hasPermission('report:trace_view')" size="small" @click="openTrace(row)">追溯</el-button>
              <el-button v-if="row.status === '已生成' && hasPermission('report:formal_review')" size="small" type="primary" @click="reviewSnapshot(row)">复核</el-button>
              <el-button v-if="row.status === '已复核' && hasPermission('report:formal_lock')" size="small" type="primary" @click="lockSnapshot(row)">锁定</el-button>
              <el-button v-if="row.status === '已锁定' && hasPermission('report:formal_unlock')" size="small" @click="unlockSnapshot(row)">解锁</el-button>
              <el-button v-if="['已生成', '已复核'].includes(row.status) && hasPermission('report:formal_void')" size="small" type="danger" @click="voidSnapshot(row)">作废</el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>
    </section>

    <el-dialog v-model="generateDialogVisible" title="生成正式报表" width="620px">
      <el-form label-width="100px">
        <el-form-item label="报表期间" required>
          <el-select v-model="generateForm.periodType" class="filter-select" @change="onGeneratePeriodTypeChange">
            <el-option label="月报" value="MONTH" />
            <el-option label="季报" value="QUARTER" />
            <el-option label="中报" value="HALF_YEAR" />
            <el-option label="年报" value="YEAR" />
          </el-select>
        </el-form-item>
        <el-form-item label="期间" required>
          <el-select v-model="generateForm.month" class="filter-select">
            <el-option v-for="period in generatePeriodOptions" :key="period.value" :label="period.label" :value="period.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="企业模板" required>
          <el-select v-model="generateForm.templateCode" class="template-select" placeholder="请选择企业模板">
            <el-option v-for="template in templateOptions" :key="template.templateCode" :label="template.templateName" :value="template.templateCode" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer><el-button @click="generateDialogVisible = false">取消</el-button><el-button type="primary" @click="generateFormal">生成</el-button></template>
    </el-dialog>

    <el-dialog v-model="importDialogVisible" title="导入正式报表" width="620px">
      <el-alert type="info" :closable="false" show-icon title="仅允许为已结账期间导入。系统会校验模板、行次、公式和勾稽关系，并生成新的正式快照，不覆盖已有报表。" />
      <el-form label-width="100px" class="report-import-form">
        <el-form-item label="报表期间" required>
          <el-select v-model="importForm.periodType" class="filter-select" @change="onImportPeriodTypeChange">
            <el-option label="月报" value="MONTH" />
            <el-option label="季报" value="QUARTER" />
            <el-option label="中报" value="HALF_YEAR" />
            <el-option label="年报" value="YEAR" />
          </el-select>
        </el-form-item>
        <el-form-item label="期间" required>
          <el-select v-model="importForm.month" class="filter-select">
            <el-option v-for="period in importPeriodOptions" :key="period.value" :label="period.label" :value="period.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="企业模板" required>
          <el-select v-model="importForm.templateCode" class="template-select" placeholder="请选择企业模板">
            <el-option v-for="template in templateOptions" :key="template.templateCode" :label="template.templateName" :value="template.templateCode" />
          </el-select>
        </el-form-item>
        <el-form-item label="报表文件" required>
          <input type="file" accept=".xlsx,.csv" @change="onImportFileChange" />
        </el-form-item>
      </el-form>
      <template #footer><el-button @click="importDialogVisible = false">取消</el-button><el-button type="primary" :loading="importing" @click="submitImport">导入并校验</el-button></template>
    </el-dialog>

    <el-dialog v-model="traceDialogVisible" title="报表追溯" width="860px">
      <el-descriptions v-if="traceSnapshot" :column="2" border>
        <el-descriptions-item label="报表名称">{{ reportName(traceSnapshot) }}</el-descriptions-item>
        <el-descriptions-item label="状态">{{ traceSnapshot.status }}</el-descriptions-item>
        <el-descriptions-item label="期间">{{ traceSnapshot.periodLabel || `${traceSnapshot.month}月` }}</el-descriptions-item>
        <el-descriptions-item label="报表编号">{{ traceSnapshot.snapshotId || '-' }}</el-descriptions-item>
        <el-descriptions-item label="模板编码">{{ traceSnapshot.templateCode || '-' }}</el-descriptions-item>
        <el-descriptions-item label="模板名称">{{ traceSnapshot.templateName || '-' }}</el-descriptions-item>
        <el-descriptions-item label="模板版本">{{ traceSnapshot.templateVersion || '-' }}</el-descriptions-item>
        <el-descriptions-item label="期间范围">{{ traceSnapshot.year }}年{{ traceSnapshot.periodStartMonth || traceSnapshot.month }}月至{{ traceSnapshot.periodEndMonth || traceSnapshot.month }}月</el-descriptions-item>
        <el-descriptions-item label="取数口径">{{ traceSnapshot.dataBasis === 'FORMAL_POSTED_ONLY' ? '正式口径（仅已记账凭证）' : traceSnapshot.dataBasis || '-' }}</el-descriptions-item>
        <el-descriptions-item label="生成方式">{{ traceSnapshot.generationMethod === 'AUTO' ? '结账自动生成' : traceSnapshot.generationMethod === 'MANUAL' ? '手动生成' : '-' }}</el-descriptions-item>
        <el-descriptions-item label="勾稽结果">{{ traceSnapshot.validation.balanced ? '通过' : `未通过（${traceSnapshot.validation.blockingItems.length}项）` }}</el-descriptions-item>
      </el-descriptions>

      <div class="section-heading trace-heading">
        <h3>取数路径</h3>
        <span>按报表项目展示来源科目或公式</span>
      </div>
      <el-table :data="traceSnapshot?.rows || []" border row-key="itemKey" empty-text="暂无追溯数据">
        <el-table-column prop="itemName" label="报表项目" min-width="180" />
        <el-table-column label="来源科目" min-width="240">
          <template #default="{ row }">
            <div v-if="row.sourceSubjects?.length" class="trace-subjects">
              <el-button
                v-for="subjectCode in row.sourceSubjects"
                :key="`${row.itemKey}-${subjectCode}`"
                link
                type="primary"
                @click="openLedgerBalance(subjectCode)"
              >
                {{ subjectCode }} 查看科目余额
              </el-button>
            </div>
            <span v-else>-</span>
          </template>
        </el-table-column>
        <el-table-column label="公式" min-width="180">
          <template #default="{ row }">{{ row.formula || '-' }}</template>
        </el-table-column>
        <el-table-column label="期末金额" width="140" align="right">
          <template #default="{ row }">{{ formatMoney(row.closingAmount) }}</template>
        </el-table-column>
      </el-table>
      <template #footer>
        <el-button type="primary" @click="traceDialogVisible = false">关闭</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  exportFinancialReport,
  exportFinancialReportsBatch,
  exportFinancialReportSnapshot,
  generateFinancialReport,
  getBalanceSheet,
  getCashFlowStatement,
  getProfitStatement,
  importFinancialReportSnapshot,
  listAccountingPeriods,
  listFinancialReportSnapshots,
  listReportTemplates,
  lockFinancialReportSnapshot,
  reviewFinancialReportSnapshot,
  recordFinancialReportPrint,
  saveCashFlowManualItem,
  unlockFinancialReportSnapshot,
  voidFinancialReportSnapshot,
  type AccountingPeriod,
  type FinancialReportResult,
  type ReportTemplateRecord
} from '../api/p1'

const permissions = (() => {
  try {
    return JSON.parse(window.localStorage.getItem('fms_permissions') || '[]') as string[]
  } catch {
    return []
  }
})()

function hasPermission(code: string) {
  return permissions.includes(code)
}

function canViewEntry(row: FinancialReportResult) {
  return hasPermission(row.status === '试算' ? 'report:trial_view' : 'report:formal_view')
}

function canExportEntry(row: FinancialReportResult) {
  return hasPermission(row.status === '试算' ? 'report:trial_export' : 'report:formal_export')
}

function canPrintEntry(row: FinancialReportResult) {
  return hasPermission(row.status === '试算' ? 'report:trial_print' : 'report:formal_print')
}
import { downloadFile } from '../utils/download'
import { buildReportTemplateLayout, type ReportTemplateLayoutCell } from '../utils/report-template-layout'
import { printFinancialReport, printFinancialReports, type FinancialReportPrintData } from '../utils/financial-report-print'
import {
  buildFinancialReportPeriodOptions,
  buildFinancialReportLayoutRows,
  filterFinancialReportSnapshots,
  financialReportPrintGuard,
  normalizeAllSelection,
  resolveProfitReportColumns
} from '../utils/financial-report-view-model'
import { noticeReportTarget } from '../utils/notice-target-filter'

const route = useRoute()
const router = useRouter()
const currentYear = new Date().getFullYear()
const tenantCode = computed(() => window.localStorage.getItem('fms_tenant') || 'demo')
const tenantName = computed(() => {
  try {
    const tenants = JSON.parse(window.localStorage.getItem('fms_auth_tenants') || '[]') as Array<{ tenantCode: string; tenantName: string }>
    return tenants.find(item => item.tenantCode === tenantCode.value)?.tenantName || tenantCode.value
  } catch { return tenantCode.value }
})
const currentOperator = (() => {
  try { return JSON.parse(window.localStorage.getItem('fms_user') || '{}')?.realName || '' } catch { return '' }
})()
const report = ref<FinancialReportResult | null>(null)
const reportDialogVisible = ref(false)
const snapshots = ref<FinancialReportResult[]>([])
const accountingPeriods = ref<AccountingPeriod[]>([])
const templates = ref<ReportTemplateRecord[]>([])
const traceSnapshot = ref<FinancialReportResult | null>(null)
const traceDialogVisible = ref(false)
const loading = ref(false)
const apiError = ref('')
const manualAmounts = reactive<Record<string, string>>({})
const selectedEntries = ref<FinancialReportResult[]>([])
const reportTableRef = ref<{ clearSelection: () => void } | null>(null)
const generateDialogVisible = ref(false)
const importDialogVisible = ref(false)
const importing = ref(false)
const importFile = ref<File | null>(null)
const reportPeriodTypeValues = ['MONTH', 'QUARTER', 'HALF_YEAR', 'YEAR']
const reportStatusValues = ['试算', '已生成', '已复核', '已锁定', '已作废']
const noticeTarget = noticeReportTarget(route.query, currentYear, reportStatusValues)
const generateForm = reactive({ periodType: 'MONTH', month: 1, templateCode: '' })
const importForm = reactive({ periodType: 'MONTH', month: 1, templateCode: '' })
let filterMonthsInitialized = noticeTarget.months.length > 0

const filters = reactive({
  year: noticeTarget.year,
  months: noticeTarget.months,
  periodTypes: [...reportPeriodTypeValues],
  statuses: noticeTarget.statuses,
  templateCode: ''
})

const reportKind = computed(() => String(route.meta.reportKind || 'balance-sheet'))
const reportKindValue = computed(() => reportKind.value as 'balance-sheet' | 'profit-statement' | 'cash-flow-statement')
const pageTitle = computed(() => {
  if (reportKind.value === 'profit-statement') return '利润表'
  if (reportKind.value === 'cash-flow-statement') return '现金流量表'
  return '资产负债表'
})
const yearOptions = computed(() => [currentYear, currentYear - 1, currentYear - 2])
const periodOptions = computed(() => buildFinancialReportPeriodOptions('MONTH', accountingPeriods.value))
const availableMonths = computed(() => periodOptions.value.map(option => option.value))
const generatePeriodOptions = computed(() => buildFinancialReportPeriodOptions(generateForm.periodType, accountingPeriods.value)
  .filter(option => availableMonths.value.includes(option.value)))
const importPeriodOptions = computed(() => buildFinancialReportPeriodOptions(importForm.periodType, accountingPeriods.value)
  .filter(option => availableMonths.value.includes(option.value)))
const currentSnapshots = computed(() => filterFinancialReportSnapshots(
  snapshots.value, pageTitle.value, filters.periodTypes, filters.months
))
const canShowTrial = computed(() => filters.periodTypes.length === 1 && filters.months.length === 1
  && isValidPeriodEnd(filters.periodTypes[0], filters.months[0]))
const reportEntries = computed(() => {
  const trial = canShowTrial.value && report.value?.status === '试算' && report.value.reportType === pageTitle.value ? [report.value] : []
  return [...trial, ...currentSnapshots.value]
})
const visibleReportEntries = computed(() => reportEntries.value.filter(entry => filters.statuses.includes(entry.status)))
const batchExportEntries = computed(() => selectedEntries.value.filter(canExportEntry))
const batchPrintEntries = computed(() => selectedEntries.value.filter(canPrintEntry))
const templateOptions = computed(() => templates.value
  .filter(template => template.enabled && !template.systemPreset && template.reportType === pageTitle.value)
  .sort((left, right) => left.templateName.localeCompare(right.templateName, 'zh-CN')))
const currentPeriodLabel = computed(() => report.value?.periodLabel || selectedPeriodLabel())
const reportLayout = computed(() => buildReportTemplateLayout(
  pageTitle.value,
  buildFinancialReportLayoutRows(report.value?.rows || []),
  pageTitle.value === '利润表'
    ? resolveProfitReportColumns(report.value?.visibleColumns, report.value?.year || filters.year, report.value?.month || filters.months[0] || 1)
    : report.value?.visibleColumns || [],
  { year: report.value?.year || filters.year, month: report.value?.month || filters.months[0] || 1 }
))

function reportCellValue(cell: ReportTemplateLayoutCell) {
  if (!cell.itemKey || !cell.amountRole) return ''
  const row = report.value?.rows.find(item => item.itemKey === cell.itemKey)
  if (!row) return ''
  if (cell.amountRole === 'opening') return formatMoney(row.openingAmount)
  if (cell.amountRole === 'period') return formatMoney(row.periodAmount)
  if (cell.amountRole === 'closing') return formatMoney(row.closingAmount)
  if (cell.amountRole === 'comparison' && cell.comparisonKey) {
    return formatMoney(row.comparisonAmounts?.[cell.comparisonKey] ?? 0)
  }
  return ''
}

function selectedPeriodLabel() {
  const periodType = filters.periodTypes[0] || 'MONTH'
  const month = filters.months[0] || 1
  if (periodType === 'QUARTER') return `第${Math.ceil(month / 3)}季度`
  if (periodType === 'HALF_YEAR') return '中报'
  if (periodType === 'YEAR') return '年报'
  return `${month}月`
}

function isValidPeriodEnd(periodType: string, month: number) {
  if (periodType === 'QUARTER') return month % 3 === 0
  if (periodType === 'HALF_YEAR') return month === 6 || month === 12
  if (periodType === 'YEAR') return month === 12
  return true
}

function onPeriodTypesChange(values: string[]) {
  filters.periodTypes = normalizeAllSelection(values, reportPeriodTypeValues)
}

function onMonthsChange(values: Array<number | 'ALL'>) {
  filters.months = normalizeAllSelection(values, availableMonths.value)
}

function onStatusesChange(values: string[]) {
  filters.statuses = normalizeAllSelection(values, reportStatusValues)
  clearReportSelection()
}

function clearReportSelection() {
  selectedEntries.value = []
  reportTableRef.value?.clearSelection()
}

function syncSinglePeriodForm(form: { periodType: string; month: number }) {
  const options = buildFinancialReportPeriodOptions(form.periodType, accountingPeriods.value)
    .filter(option => availableMonths.value.includes(option.value))
  if (!options.some(option => option.value === form.month)) form.month = options[0]?.value || availableMonths.value[0] || 1
}

function onGeneratePeriodTypeChange() {
  syncSinglePeriodForm(generateForm)
}

function onImportPeriodTypeChange() {
  syncSinglePeriodForm(importForm)
}

function formatMoney(value: number | string | null | undefined) {
  return Number(value || 0).toFixed(2)
}

function reportName(row: FinancialReportResult) {
  return `${row.year}年${row.periodLabel || `${row.month}月`}${row.reportType}`
}

function reportRowKey(row: FinancialReportResult) {
  return row.snapshotId || `trial-${row.reportType}`
}

function resetFilters() {
  filters.year = currentYear
  filters.periodTypes = [...reportPeriodTypeValues]
  filters.months = [...availableMonths.value]
  filters.statuses = [...reportStatusValues]
  filters.templateCode = ''
  clearReportSelection()
  loadData()
}

function canEditCashFlow(itemKey: string) {
  const row = report.value?.rows.find(item => item.itemKey === itemKey)
  return hasPermission('report:cashflow_manual')
    && reportKind.value === 'cash-flow-statement'
    && report.value?.status === '试算'
    && row?.manualPeriodAmount !== null
    && row?.manualPeriodAmount !== undefined
}

function selectAmountText(event: FocusEvent) {
  const target = event.target as HTMLInputElement | null
  target?.select()
}

function syncManualAmounts() {
  for (const row of report.value?.rows || []) {
    if (canEditCashFlow(row.itemKey)) {
      manualAmounts[row.itemKey] = formatMoney(row.manualPeriodAmount)
    }
  }
}

async function saveManualAmount(itemKey: string) {
  const amount = Number(manualAmounts[itemKey])
  if (!Number.isFinite(amount)) {
    ElMessage.warning('请输入有效金额')
    return
  }
  try {
    report.value = await saveCashFlowManualItem({
      tenantCode: tenantCode.value,
      year: report.value?.year || filters.year,
      month: report.value?.month || filters.months[0] || 1,
      itemKey,
      periodAmount: amount,
      remark: '报表页面人工补录'
    })
    syncManualAmounts()
    ElMessage.success('现金流量项目已保存')
  } catch (error) {
    ElMessage.error(`${pageTitle.value}保存失败，请检查后端服务和报表权限。`)
  }
}

async function handleExport(command: string | number | object, entry = report.value) {
  const format = command === 'xlsx' ? 'xlsx' : 'csv'
  if (!entry) return
  try {
    const fileName = await downloadFile(await exportFinancialReport({
      tenantCode: tenantCode.value,
      year: entry.year,
      month: entry.month,
      periodType: entry.periodType || 'MONTH',
      templateCode: entry.templateCode || undefined,
      reportKind: reportKindValue.value,
      format
    }))
    ElMessage.success(`导出文件已生成：${fileName}`)
  } catch (error) {
    ElMessage.error('导出报表失败')
  }
}

async function printPage() {
  const guard = financialReportPrintGuard(report.value?.rows)
  if (!guard.allowed) {
    ElMessage.warning(guard.message)
    return
  }
  if (!report.value) return
  try {
    await recordFinancialReportPrint({
      tenantCode: tenantCode.value,
      year: report.value.year,
      month: report.value.month,
      reportKind: reportKindValue.value,
      periodType: report.value.periodType || 'MONTH',
      snapshotId: report.value.snapshotId || undefined
    })
  } catch {
    ElMessage.error('打印审计记录失败，已取消打印。')
    return
  }
  const opened = printFinancialReport(financialReportPrintData(report.value))
  if (!opened) ElMessage.warning('浏览器阻止了打印窗口，请允许弹出窗口后重试。')
}

function financialReportPrintData(entry: FinancialReportResult): FinancialReportPrintData {
  const layout = buildReportTemplateLayout(
    entry.reportType,
    buildFinancialReportLayoutRows(entry.rows),
    entry.reportType === '利润表'
      ? resolveProfitReportColumns(entry.visibleColumns, entry.year, entry.month)
      : entry.visibleColumns || [],
    { year: entry.year, month: entry.month }
  )
  return {
    tenantName: tenantName.value,
    periodLabel: `${entry.year}年 ${entry.periodLabel || `${entry.month}月`}`,
    reportType: entry.reportType,
    preparedBy: entry.preparedBy || currentOperator,
    reviewedBy: entry.reviewedBy,
    validationText: entry.validation.balanced ? '关键勾稽通过。' : entry.validation.blockingItems.join('；'),
    rows: entry.rows,
    visibleColumns: layout.headers,
    year: entry.year,
    month: entry.month
  }
}

async function exportEntry(entry: FinancialReportResult, format: 'xlsx' | 'csv') {
  useSnapshot(entry)
  if (entry.snapshotId) {
    try {
      const fileName = await downloadFile(await exportFinancialReportSnapshot(entry.snapshotId, format))
      ElMessage.success(`导出文件已生成：${fileName}`)
    } catch {
      ElMessage.error('导出正式报表失败')
    }
    return
  }
  await handleExport(format, entry)
}

async function printEntry(entry: FinancialReportResult) {
  useSnapshot(entry)
  await printPage()
}

async function batchExport() {
  if (!selectedEntries.value.length) {
    ElMessage.warning('请先选择报表')
    return
  }
  if (batchExportEntries.value.length !== selectedEntries.value.length) {
    ElMessage.warning('所选报表中包含无导出权限项')
    return
  }
  try {
    const fileName = await downloadFile(await exportFinancialReportsBatch({
      tenantCode: tenantCode.value,
      reportKind: reportKindValue.value,
      items: batchExportEntries.value.map(entry => ({
        snapshotId: entry.snapshotId || undefined,
        year: entry.year,
        month: entry.month,
        periodType: entry.periodType || 'MONTH',
        templateCode: entry.templateCode || undefined
      }))
    }))
    ElMessage.success(`已将 ${batchExportEntries.value.length} 张报表合并导出：${fileName}`)
  } catch {
    ElMessage.error('批量导出报表失败')
  }
}

async function batchPrint() {
  if (!selectedEntries.value.length) {
    ElMessage.warning('请先选择报表')
    return
  }
  if (batchPrintEntries.value.length !== selectedEntries.value.length) {
    ElMessage.warning('所选报表中包含无打印权限项')
    return
  }
  if (batchPrintEntries.value.some(entry => !financialReportPrintGuard(entry.rows).allowed)) {
    ElMessage.warning('所选报表中包含无可打印数据的报表')
    return
  }
  try {
    for (const entry of batchPrintEntries.value) {
      await recordFinancialReportPrint({
        tenantCode: tenantCode.value,
        year: entry.year,
        month: entry.month,
        reportKind: reportKindValue.value,
        periodType: entry.periodType || 'MONTH',
        snapshotId: entry.snapshotId || undefined
      })
    }
  } catch {
    ElMessage.error('打印审计记录失败，已取消打印。')
    return
  }
  const opened = printFinancialReports(batchPrintEntries.value.map(financialReportPrintData))
  if (!opened) ElMessage.warning('浏览器阻止了打印窗口，请允许弹出窗口后重试。')
}

function onImportFileChange(event: Event) {
  importFile.value = (event.target as HTMLInputElement).files?.[0] || null
}

function openImportDialog() {
  importForm.periodType = 'MONTH'
  importForm.month = availableMonths.value.at(-1) || 1
  importForm.templateCode = templateOptions.value.length === 1 ? templateOptions.value[0].templateCode : ''
  syncSinglePeriodForm(importForm)
  importDialogVisible.value = true
}

async function submitImport() {
  if (!importForm.templateCode || !importFile.value) {
    ElMessage.warning('请选择企业模板和报表文件')
    return
  }
  importing.value = true
  try {
    await importFinancialReportSnapshot({
      tenantCode: tenantCode.value,
      year: filters.year,
      month: importForm.month,
      periodType: importForm.periodType,
      reportKind: reportKindValue.value,
      templateCode: importForm.templateCode,
      file: importFile.value
    })
    ElMessage.success('报表已导入并生成正式快照')
    importDialogVisible.value = false
    await loadData()
  } catch (error) {
    ElMessage.error('导入失败，请检查期间状态、模板和报表勾稽关系')
  } finally {
    importing.value = false
  }
}

function useSnapshot(snapshot: FinancialReportResult) {
  report.value = snapshot
  syncManualAmounts()
  reportDialogVisible.value = true
}

function openTrace(snapshot: FinancialReportResult) {
  traceSnapshot.value = snapshot
  traceDialogVisible.value = true
}

function openLedgerBalance(subjectCode: string) {
  traceDialogVisible.value = false
  const tracePeriodType = traceSnapshot.value?.periodType || 'MONTH'
  const endMonth = traceSnapshot.value?.month || filters.months[0] || 1
  const startMonth = tracePeriodType === 'YEAR'
    ? 1
    : tracePeriodType === 'HALF_YEAR'
      ? Math.max(1, endMonth - 5)
      : tracePeriodType === 'QUARTER'
        ? Math.max(1, endMonth - 2)
        : endMonth
  router.push({
    path: '/ledger-balance',
    query: {
      year: String(traceSnapshot.value?.year || filters.year),
      startMonth: String(startMonth),
      endMonth: String(endMonth),
      subjectCode
    }
  })
}

async function reviewSnapshot(snapshot: FinancialReportResult) {
  if (!snapshot.snapshotId) return
  await reviewFinancialReportSnapshot(snapshot.snapshotId)
  ElMessage.success('报表已复核')
  await loadData()
}

async function lockSnapshot(snapshot: FinancialReportResult) {
  if (!snapshot.snapshotId) return
  await lockFinancialReportSnapshot(snapshot.snapshotId)
  ElMessage.success('报表已锁定')
  await loadData()
}

async function unlockSnapshot(snapshot: FinancialReportResult) {
  if (!snapshot.snapshotId) return
  await unlockFinancialReportSnapshot(snapshot.snapshotId)
  ElMessage.success('报表已解锁')
  await loadData()
}

async function voidSnapshot(snapshot: FinancialReportResult) {
  if (!snapshot.snapshotId) return
  await ElMessageBox.confirm('作废后该正式报表仅保留追溯，不再作为有效报表使用。确认作废？', '作废正式报表', { type: 'warning' })
  await voidFinancialReportSnapshot(snapshot.snapshotId)
  ElMessage.success('报表已作废')
  await loadData()
}

async function loadData() {
  loading.value = true
  apiError.value = ''
  try {
    const [periods, reportTemplates, reportSnapshots] = await Promise.all([
      listAccountingPeriods({ tenantCode: tenantCode.value, year: filters.year }),
      listReportTemplates({ tenantCode: tenantCode.value, reportType: pageTitle.value }),
      listFinancialReportSnapshots(tenantCode.value, filters.year)
    ])
    accountingPeriods.value = periods.periods
    templates.value = reportTemplates
    const validMonths = buildFinancialReportPeriodOptions('MONTH', accountingPeriods.value).map(option => option.value)
    if (!filterMonthsInitialized) {
      filters.months = [...validMonths]
      filterMonthsInitialized = true
    } else {
      filters.months = filters.months.filter(month => validMonths.includes(month))
      if (!filters.months.length) filters.months = [...validMonths]
    }
    if (filters.templateCode && !templateOptions.value.some(template => template.templateCode === filters.templateCode)) {
      filters.templateCode = ''
    }
    snapshots.value = reportSnapshots
    if (canShowTrial.value) await loadTrial()
    else report.value = null
  } catch (error) {
    apiError.value = `${pageTitle.value}加载失败，请检查后端服务和报表权限。`
    ElMessage.error(apiError.value)
  } finally {
    loading.value = false
  }
}

async function loadTrial() {
  loading.value = true
  apiError.value = ''
  try {
    const month = filters.months[0]
    const periodType = filters.periodTypes[0]
    if (reportKind.value === 'profit-statement') {
      report.value = await getProfitStatement(tenantCode.value, filters.year, month, periodType, filters.templateCode)
    } else if (reportKind.value === 'cash-flow-statement') {
      report.value = await getCashFlowStatement(tenantCode.value, filters.year, month, periodType, filters.templateCode)
    } else {
      report.value = await getBalanceSheet(tenantCode.value, filters.year, month, periodType, filters.templateCode)
    }
    syncManualAmounts()
  } catch (error) {
    apiError.value = `${pageTitle.value}加载失败，请检查后端服务和报表权限。`
    ElMessage.error(apiError.value)
  } finally {
    loading.value = false
  }
}

function openGenerateDialog() {
  if (templateOptions.value.length === 0) {
    ElMessage.warning('暂无已启用企业模板，请先基于系统预置模板新建并启用。')
    return
  }
  generateForm.periodType = 'MONTH'
  generateForm.month = availableMonths.value.at(-1) || 1
  generateForm.templateCode = templateOptions.value.length === 1 ? templateOptions.value[0].templateCode : ''
  syncSinglePeriodForm(generateForm)
  generateDialogVisible.value = true
}

async function generateFormal() {
  if (!generateForm.templateCode) {
    ElMessage.warning('请选择本次生成使用的企业模板。')
    return
  }
  const duplicated = snapshots.value.some(snapshot => snapshot.reportType === pageTitle.value
    && snapshot.templateCode === generateForm.templateCode
    && snapshot.month === generateForm.month
    && snapshot.periodType === generateForm.periodType && snapshot.status !== '已作废')
  if (duplicated) {
    ElMessage.warning('该模板在所选期间已生成正式报表。')
    return
  }
  try {
    report.value = await generateFinancialReport(
      tenantCode.value, filters.year, generateForm.month, reportKindValue.value, generateForm.periodType, generateForm.templateCode
    )
    ElMessage.success('正式报表已生成')
    generateDialogVisible.value = false
    await loadData()
  } catch (error) {
    ElMessage.error('正式报表未生成，请先完成结账并处理勾稽差异')
  }
}

watch(() => route.meta.reportKind, () => {
  report.value = null
  loadData()
})
onMounted(loadData)
</script>

<style scoped>
.financial-report-page {
  gap: 16px;
  width: 100%;
  min-width: 0;
  grid-template-columns: minmax(0, 1fr);
}

.financial-report-page > * {
  min-width: 0;
}

.report-filter {
  align-items: flex-start;
}

.amount-edit {
  display: flex;
  gap: 8px;
  justify-content: flex-end;
}

.cash-flow-amount {
  display: grid;
  gap: 6px;
  justify-items: end;
}

.manual-amount-label {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  white-space: nowrap;
}

.amount-input {
  width: 120px;
}

.template-select {
  width: 300px;
}

.multi-filter-select {
  width: 240px;
}

.secondary-text {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.trace-heading {
  margin-top: 18px;
}

.trace-subjects {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.financial-report-paper {
  background: #fff;
  color: #1f2937;
  padding: 18px;
}

:deep(.financial-report-dialog .el-dialog__header) {
  display: none;
}

.financial-report-paper > h3 {
  margin: 0 0 10px;
  text-align: center;
  font-size: 22px;
}

.report-paper-meta,
.report-signatures {
  display: flex;
  justify-content: space-between;
  gap: 16px;
  margin: 10px 0;
}

.formal-report-scroll { overflow-x: auto; }
.formal-report-table { width: 100%; min-width: 860px; border-collapse: collapse; table-layout: fixed; }
.formal-report-table th,
.formal-report-table td { border: 1px solid #dcdfe6; padding: 7px 8px; overflow-wrap: anywhere; vertical-align: middle; }
.formal-report-table th { background: #f5f7fa; font-weight: 700; }
.formal-report-table .is-money { text-align: right; font-variant-numeric: tabular-nums; }
.formal-report-table .is-bold { font-weight: 700; }
.report-validation-notes { margin-top: 12px; line-height: 1.6; }
.report-validation-notes p { margin: 4px 0; }
.report-signatures { margin-top: 16px; }
.signature-reserved {
  flex: 0 0 220px;
  min-width: 220px;
  text-align: left;
  white-space: nowrap;
}
</style>
