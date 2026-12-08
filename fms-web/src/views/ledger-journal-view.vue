<template>
  <section class="page-stack">
    <div class="page-header">
      <div>
        <h2>日记账</h2>
        <p>展示现金和银行科目的已记账凭证明细。</p>
      </div>
      <div class="header-actions">
        <el-dropdown v-if="hasStoredPermission('ledger:export')" @command="handleExport">
          <el-button>导出</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="xlsx">导出 Excel</el-dropdown-item>
              <el-dropdown-item command="csv">导出 CSV</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button v-if="hasStoredPermission('ledger:print')" @click="printPage">打印</el-button>
        <el-button @click="refreshData">刷新</el-button>
      </div>
    </div>

    <el-alert v-if="apiError" class="page-alert" type="error" show-icon :closable="false" :title="apiError" />
    <el-alert v-if="queryPage?.isTrial" type="warning" title="非正式/试算口径（含未记账凭证）" :closable="false" />
    <p v-if="queryPage?.detailStartPeriod">系统明细账起始期间：{{ queryPage.detailStartPeriod }}</p>

    <el-form class="filter-bar" :inline="true" :model="filters">
      <el-form-item label="年度">
        <el-select v-model="filters.year" class="filter-select" @change="handleYearChange">
          <el-option v-for="year in yearOptions" :key="year" :label="`${year}年`" :value="year" />
        </el-select>
      </el-form-item>
      <el-form-item label="起始期间">
        <el-select v-model="filters.startPeriodId" class="filter-select" placeholder="请选择期间" @change="chooseStartPeriod">
          <el-option v-for="period in periodOptions" :key="period.id" :label="`${period.month}月`" :value="period.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="结束期间">
        <el-select v-model="filters.endPeriodId" class="filter-select" placeholder="请选择期间">
          <el-option v-for="period in periodOptions" :key="period.id" :label="`${period.month}月`" :value="period.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="起始日期">
        <el-date-picker v-model="filters.startDate" type="date" value-format="YYYY-MM-DD" placeholder="所选期间起始日" />
      </el-form-item>
      <el-form-item label="结束日期">
        <el-date-picker v-model="filters.endDate" type="date" value-format="YYYY-MM-DD" placeholder="所选期间结束日" />
      </el-form-item>
      <el-form-item label="科目类别">
        <el-select v-model="filters.accountKind" class="filter-select" @change="filters.subjectId = ''">
          <el-option label="全部" value="" />
          <el-option label="现金" value="CASH" />
          <el-option label="银行" value="BANK" />
        </el-select>
      </el-form-item>
      <el-form-item label="科目">
        <el-select v-model="filters.subjectId" class="form-control" filterable clearable placeholder="全部科目">
          <el-option v-for="subject in subjectOptions" :key="subject.id" :value="subject.id" :label="subject.label" />
        </el-select>
      </el-form-item>
      <el-form-item label="关键词">
        <el-input v-model.trim="filters.keyword" class="form-control" placeholder="科目编码、名称或摘要" clearable />
      </el-form-item>
      <el-form-item v-if="hasStoredPermission('ledger:auxiliary_view')" label="辅助维度">
        <el-select v-model="filters.dimensionCode" class="filter-select" clearable :value-on-clear="''" placeholder="全部" @change="handleDimensionChange">
          <el-option
            v-for="dimension in dimensionTypes"
            :key="dimension.dimCode"
            :label="dimension.displayName"
            :value="dimension.dimCode"
          />
        </el-select>
      </el-form-item>
      <el-form-item v-if="hasStoredPermission('ledger:auxiliary_view')" label="维度值或分组">
        <LedgerAuxiliaryTarget v-model="filters.auxiliaryTarget" v-model:legacy-value-code="filters.dimensionValueCode"
          class="filter-select" ledger-type="journal" :tenant-code="tenantCode" :year="filters.year"
          :dimension-code="filters.dimensionCode" />
      </el-form-item>
      <el-form-item label="查询口径">
        <el-select v-model="filters.includeUnposted" class="filter-select">
          <el-option label="正式口径" :value="false" />
          <el-option v-if="hasStoredPermission('ledger:unposted.view')" label="非正式口径（用于查询和试算）" :value="true" />
        </el-select>
      </el-form-item>
      <el-form-item class="filter-actions">
        <el-button @click="resetFilters">重置</el-button>
        <el-button type="primary" @click="loadData()">查询</el-button>
      </el-form-item>
    </el-form>

    <el-table v-loading="loading" :data="filteredRows" border row-key="entryId" empty-text="暂无日记账数据">
      <el-table-column prop="voucherDate" label="凭证日期" width="120" />
      <el-table-column label="内部编号" width="160">
        <template #default="{ row }">
          <el-button v-if="hasStoredPermission('ledger:voucher.drill')" link type="primary" @click="openVoucherDetail(row)">{{ row.internalNo }}</el-button>
          <span v-else>{{ row.internalNo }}</span>
        </template>
      </el-table-column>
      <el-table-column label="正式编号" width="160">
        <template #default="{ row }">
          <template v-if="row.formalNo">
            <el-button v-if="hasStoredPermission('ledger:voucher.drill')" link type="primary" @click="openVoucherDetail(row)">{{ row.formalNo }}</el-button>
            <span v-else>{{ row.formalNo }}</span>
          </template>
          <span v-else>未记账</span>
        </template>
      </el-table-column>
      <el-table-column v-if="queryPage?.isTrial" prop="voucherStatus" label="凭证状态" width="105" />
      <el-table-column prop="subjectCode" label="科目编码" width="120" />
      <el-table-column prop="subjectName" label="科目名称" min-width="150" />
      <el-table-column prop="summary" label="摘要" min-width="180" />
      <el-table-column label="借方金额" width="130" align="right">
        <template #default="{ row }">{{ formatMoney(row.debitAmount) }}</template>
      </el-table-column>
      <el-table-column label="贷方金额" width="130" align="right">
        <template #default="{ row }">{{ formatMoney(row.creditAmount) }}</template>
      </el-table-column>
      <el-table-column label="余额" width="130" align="right">
        <template #default="{ row }">{{ formatMoney(row.balance) }}</template>
      </el-table-column>
    </el-table>
    <el-alert v-if="queryPage?.scopeCompleteness !== 'COMPLETE' && queryPage" :title="queryPage.missingRanges.map(item => item.message).join('；')" type="warning" :closable="false" />
    <el-pagination v-if="queryPage" :current-page="queryPage.pageNo" :page-size="queryPage.pageSize" :total="Number(queryPage.totalCount)"
      layout="total, prev, pager, next" :disabled="loading" @current-change="loadData" />
    <LedgerVoucherDetail ref="voucherDetail" ledger-type="journal" :snapshot="queryPage" />
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import LedgerVoucherDetail from './ledger-voucher-detail.vue'
import { ElMessage } from 'element-plus'
import {
  getApiErrorMessage,
  exportLedger,
  getCashBankJournal,
  recordLedgerPrint,
  listLedgerPeriods,
  listLedgerDimensions,
  listLedgerSubjects,
  type LedgerJournalAccountKind,
  type LedgerFilterSubject,
  type LedgerFilterPeriod,
  type LedgerFilterDimension,
  type LedgerEntryRow
} from '../api/p1'
import { downloadFile } from '../utils/download'
import { formatLedgerAmount as formatMoney, ledgerPrintGuard } from '../utils/ledger-print'
import { useLedgerQueryPage, ledgerAuxiliaryParameters } from '../utils/ledger-query-page'
import LedgerAuxiliaryTarget from './ledger-auxiliary-target.vue'
import { hasStoredPermission } from '../utils/stored-permission'

const currentYear = Number(new Intl.DateTimeFormat('en', { timeZone: 'Asia/Shanghai', year: 'numeric' }).format(new Date()))
const voucherDetail = ref<InstanceType<typeof LedgerVoucherDetail> | null>(null)
const tenantCode = computed(() => window.localStorage.getItem('fms_tenant') || 'demo')
const loading = ref(false)
const apiError = ref('')
const rows = ref<LedgerEntryRow[]>([])
const { page: queryPage, begin: beginPage } = useLedgerQueryPage(() => { rows.value = []; loading.value = false })
const accountingPeriods = ref<LedgerFilterPeriod[]>([])
const subjects = ref<LedgerFilterSubject[]>([])
const dimensionTypes = ref<LedgerFilterDimension[]>([])

const filters = reactive({
  includeUnposted: false,
  year: currentYear,
  startPeriodId: '',
  endPeriodId: '',
  startDate: '',
  endDate: '',
  accountKind: '' as '' | LedgerJournalAccountKind,
  subjectId: '',
  keyword: '',
  dimensionCode: '',
  dimensionValueCode: '',
  auxiliaryTarget: ''
})

const yearOptions = computed(() => [currentYear, currentYear - 1, currentYear - 2])
const periodOptions = computed(() => accountingPeriods.value.filter(period => period.status !== '停用'))
const subjectOptions = computed(() => subjects.value.flatMap(subject =>
  subject.subjectId && (!filters.accountKind || filters.accountKind === subject.accountKind)
    ? [{ id: subject.subjectId, label: `${subject.subjectCode} ${subject.subjectName}` }] : []))
const filteredRows = computed(() => rows.value)

function handleDimensionChange() {
  filters.dimensionValueCode = ''
  filters.auxiliaryTarget = ''
}

function chooseStartPeriod() {
  if (!filters.endPeriodId) filters.endPeriodId = filters.startPeriodId
}

function queryFilters() {
  const first = periodOptions.value.find(period => period.id === filters.startPeriodId)
  const last = periodOptions.value.find(period => period.id === filters.endPeriodId)
  if (!first || !last || first.month > last.month) throw new Error('请选择同年度有效的起止期间')
  const startDate = filters.startDate || first.startDate
  const endDate = filters.endDate || last.endDate
  if (startDate < first.startDate || endDate > last.endDate || startDate > endDate) {
    throw new Error('日期须在所选会计期间内，且起始日期不得晚于结束日期')
  }
  return {
    startPeriodId: first.id,
    endPeriodId: last.id,
    startDate: filters.startDate || undefined,
    endDate: filters.endDate || undefined,
    accountKind: filters.accountKind || undefined,
    subjectId: filters.subjectId || undefined,
    keyword: filters.keyword || undefined,
    ...ledgerAuxiliaryParameters(filters)
  }
}

async function handleYearChange() {
  const pending = beginPage(1)
  accountingPeriods.value = []
  subjects.value = []
  filters.startPeriodId = ''
  filters.endPeriodId = ''
  filters.startDate = ''
  filters.endDate = ''
  filters.subjectId = ''
  filters.dimensionCode = ''
  handleDimensionChange()
  dimensionTypes.value = []
  apiError.value = ''
  const year = filters.year
  const tenant = tenantCode.value
  try {
    const [periods, options, auxiliary] = await Promise.all([
      listLedgerPeriods('journal', tenant, year),
      listLedgerSubjects('journal', tenant, year),
      hasStoredPermission('ledger:auxiliary_view') ? listLedgerDimensions('journal', tenant, year) : null
    ])
    if (!pending.current()) return
    accountingPeriods.value = periods.periods
    subjects.value = options.subjects
    dimensionTypes.value = auxiliary?.dimensions.filter(dimension => dimension.enabled) || []
    const current = periodOptions.value.find(period => period.current)
    filters.startPeriodId = current?.id || ''
    filters.endPeriodId = current?.id || ''
  } catch (error) {
    if (pending.current()) apiError.value = getApiErrorMessage(error, '日记账筛选资料加载失败')
  }
}

async function refreshData() {
  if (!accountingPeriods.value.length) await handleYearChange()
  if (accountingPeriods.value.length) await loadData()
}

async function resetFilters() {
  filters.includeUnposted = false
  filters.year = currentYear
  filters.keyword = ''
  filters.accountKind = ''
  await handleYearChange()
  if (!apiError.value && filters.startPeriodId) await loadData()
}

async function loadData(pageNo = 1) {
  const pending = beginPage(pageNo)
  loading.value = true
  apiError.value = ''
  try {
    const result = await getCashBankJournal(tenantCode.value, filters.year, 0, {
      includeUnposted: filters.includeUnposted,
      ...queryFilters(), ...pending.params
    })
    if (!pending.accept(result)) return
    rows.value = result.rows
  } catch (error) {
    if (!pending.current()) return
    pending.reject()
    apiError.value = getApiErrorMessage(error, '日记账加载失败，请检查后端服务和账簿权限。')
    ElMessage.error(apiError.value)
  } finally {
    if (pending.current()) loading.value = false
  }
}

async function handleExport(format: 'csv' | 'xlsx') {
  try {
    if (!queryPage.value) { ElMessage.warning('请先查询账簿'); return }
    const fileName = await downloadFile(await exportLedger({
      querySnapshotRef: queryPage.value.querySnapshotRef, queryDigest: queryPage.value.queryDigest,
      ledgerType: 'cash-bank-journal',
      format
    }))
    ElMessage.success(`导出文件已保存：${fileName}`)
  } catch (error) {
    if ((error as Error).name !== 'AbortError') ElMessage.error(getApiErrorMessage(error, '导出账簿失败'))
  }
}

async function printPage() {
  const guard = ledgerPrintGuard(filteredRows.value)
  if (!guard.allowed) {
    ElMessage.warning(guard.message)
    return
  }
  try {
    if (!queryPage.value) { ElMessage.warning('请先查询账簿'); return }
    const originalRows = rows.value
    const snapshot = queryPage.value
    const printed = await recordLedgerPrint<LedgerEntryRow>({
      querySnapshotRef: snapshot.querySnapshotRef, queryDigest: snapshot.queryDigest,
      ledgerType: 'cash-bank-journal'
    })
    if (queryPage.value !== snapshot) return
    rows.value = printed.rows
    try { await nextTick(); if (queryPage.value === snapshot) window.print() } finally { if (queryPage.value === snapshot) rows.value = originalRows }
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '打印权限校验或审计记录失败'))
  }
}

function openVoucherDetail(row: LedgerEntryRow) {
  void voucherDetail.value?.open(row)
}

onMounted(async () => {
  await resetFilters()
})
</script>
