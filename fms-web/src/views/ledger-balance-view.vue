<template>
  <section class="page-stack">
    <div class="page-header">
      <div>
        <h2>科目余额表</h2>
        <p>按会计期间汇总期初、本期发生额和期末余额，正式口径仅统计已记账凭证。</p>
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
        <el-button @click="loadData()">刷新</el-button>
      </div>
    </div>

    <el-alert v-if="apiError" class="page-alert" type="error" show-icon :closable="false" :title="apiError" />
    <el-alert v-if="queryPage?.isTrial" type="warning" title="非正式/试算口径（含未记账凭证）" :closable="false" />
    <p v-if="queryPage?.detailStartPeriod">系统明细账起始期间：{{ queryPage.detailStartPeriod }}</p>

    <el-form class="filter-bar" :inline="true" :model="filters">
      <el-form-item label="年度">
        <el-select v-model="filters.year" class="filter-select">
          <el-option v-for="year in yearOptions" :key="year" :label="`${year}年`" :value="year" />
        </el-select>
      </el-form-item>
      <el-form-item label="查询方式">
        <el-select v-model="filters.rangePreset" class="filter-select" @change="applyRangePreset">
          <el-option label="按月" value="MONTH" />
          <el-option label="按季" value="QUARTER" />
          <el-option label="按年" value="YEAR" />
          <el-option label="自定义区间" value="CUSTOM" />
        </el-select>
      </el-form-item>
      <el-form-item label="起始期间">
        <el-select v-model="filters.startMonth" class="filter-select">
          <el-option label="请选择期间" :value="0" disabled />
          <el-option v-for="period in selectablePeriods" :key="period.value" :label="period.label" :value="period.value" />
        </el-select>
      </el-form-item>
      <el-form-item label="结束期间">
        <el-select v-model="filters.endMonth" class="filter-select">
          <el-option label="请选择期间" :value="0" disabled />
          <el-option v-for="period in selectablePeriods" :key="period.value" :label="period.label" :value="period.value" />
        </el-select>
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
          class="filter-select" ledger-type="trial-balance" :tenant-code="tenantCode" :year="filters.year"
          :dimension-code="filters.dimensionCode" />
      </el-form-item>
      <el-form-item label="关键词">
        <el-input v-model.trim="filters.keyword" class="form-control" placeholder="科目编码或名称" clearable />
      </el-form-item>
      <el-form-item label="科目级次">
        <el-select v-model="filters.subjectLevel" class="filter-select">
          <el-option label="全部" value="ALL" />
          <el-option label="一级" value="FIRST" />
          <el-option label="末级" value="LEAF" />
        </el-select>
      </el-form-item>
      <el-form-item label="起始科目编码"><el-input v-model.trim="filters.subjectCodeFrom" class="form-control" clearable /></el-form-item>
      <el-form-item label="结束科目编码"><el-input v-model.trim="filters.subjectCodeTo" class="form-control" clearable /></el-form-item>
      <el-form-item label="余额方向">
        <el-select v-model="filters.balanceDirection" class="filter-select">
          <el-option label="全部" value="" />
          <el-option label="借方" value="DEBIT" />
          <el-option label="贷方" value="CREDIT" />
        </el-select>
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

    <div class="summary-grid four-columns">
      <div class="summary-item">
        <span>所选范围本期借方</span>
        <strong>{{ formatMoney(summary?.periodDebitTotal) }}</strong>
      </div>
      <div class="summary-item">
        <span>所选范围本期贷方</span>
        <strong>{{ formatMoney(summary?.periodCreditTotal) }}</strong>
      </div>
      <div class="summary-item">
        <span>所选范围期末借方</span>
        <strong>{{ formatMoney(summary?.closingDebitTotal) }}</strong>
      </div>
      <div class="summary-item">
        <span>所选范围期末贷方</span>
        <strong>{{ formatMoney(summary?.closingCreditTotal) }}</strong>
      </div>
      <div class="summary-item">
        <span>已读取范围借贷差额</span>
        <el-tag v-if="summary?.balanced === false" type="danger">{{ formattedDifference }}</el-tag>
        <strong v-else>{{ formattedDifference }}</strong>
      </div>
    </div>

    <p>父级包含下级，合计不重复累计父子行。期初、期末借贷合计按原记账科目分别汇总。</p>
    <el-table v-loading="loading" :data="filteredRows" border row-key="subjectCode" empty-text="暂无科目余额">
      <el-table-column label="科目编码" width="130">
        <template #default="{ row }">
          <el-button v-if="hasStoredPermission('ledger:general_view')" link type="primary" @click="openGeneralLedger(row)">{{ row.subjectCode }}</el-button>
          <span v-else>{{ row.subjectCode }}</span>
        </template>
      </el-table-column>
      <el-table-column label="科目名称" min-width="180">
        <template #default="{ row }">
          <el-button v-if="hasStoredPermission('ledger:general_view')" link type="primary" @click="openGeneralLedger(row)">{{ row.subjectName }}</el-button>
          <span v-else>{{ row.subjectName }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="category" label="科目类别" width="110" />
      <el-table-column label="余额方向" width="100">
        <template #default="{ row }">{{ row.balanceDirection === 'DEBIT' ? '借' : row.balanceDirection === 'CREDIT' ? '贷' : row.balanceDirection === null ? '平' : '—' }}</template>
      </el-table-column>
      <el-table-column label="期初借方" width="130" align="right">
        <template #default="{ row }">{{ formatMoney(row.openingDebit) }}</template>
      </el-table-column>
      <el-table-column label="期初贷方" width="130" align="right">
        <template #default="{ row }">{{ formatMoney(row.openingCredit) }}</template>
      </el-table-column>
      <el-table-column label="本期借方" width="130" align="right">
        <template #default="{ row }">{{ formatMoney(row.periodDebit) }}</template>
      </el-table-column>
      <el-table-column label="本期贷方" width="130" align="right">
        <template #default="{ row }">{{ formatMoney(row.periodCredit) }}</template>
      </el-table-column>
      <el-table-column label="期末借方" width="130" align="right">
        <template #default="{ row }">{{ formatMoney(row.closingDebit) }}</template>
      </el-table-column>
      <el-table-column label="期末贷方" width="130" align="right">
        <template #default="{ row }">{{ formatMoney(row.closingCredit) }}</template>
      </el-table-column>
      <el-table-column label="本年累计借方" width="150" align="right"><template #default="{ row }">{{ formatMoney(row.yearToDateDebit) }}</template></el-table-column>
      <el-table-column label="本年累计贷方" width="150" align="right"><template #default="{ row }">{{ formatMoney(row.yearToDateCredit) }}</template></el-table-column>
    </el-table>
    <el-alert v-if="queryPage?.scopeCompleteness !== 'COMPLETE' && queryPage" :title="queryPage.missingRanges.map(item => item.message).join('；')" type="warning" :closable="false" />
    <el-pagination v-if="queryPage" :current-page="queryPage.pageNo" :page-size="queryPage.pageSize" :total="Number(queryPage.totalCount)"
      layout="total, prev, pager, next" :disabled="loading" @current-change="loadData" />
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  getLedgerSnapshot,
  type LedgerPageRequest,
  type TrialBalanceResult,
  getApiErrorMessage,
  exportLedger,
  getTrialBalance,
  recordLedgerPrint,
  listLedgerPeriods,
  listLedgerDimensions,
  type LedgerFilterDimension,
  type LedgerFilterPeriod,
  type LedgerBalanceRow,
  type LedgerSummary
} from '../api/p1'
import { downloadFile } from '../utils/download'
import { buildLedgerPeriodOptions } from '../utils/ledger-period-options'
import { formatLedgerAmount as formatMoney, ledgerPrintGuard } from '../utils/ledger-print'
import { useLedgerQueryPage, restoreLedgerPage, rememberLedgerPage, ledgerAuxiliaryParameters } from '../utils/ledger-query-page'
import LedgerAuxiliaryTarget from './ledger-auxiliary-target.vue'
import { hasStoredPermission } from '../utils/stored-permission'

const currentYear = Number(new Intl.DateTimeFormat('en', { timeZone: 'Asia/Shanghai', year: 'numeric' }).format(new Date()))
const router = useRouter()
const route = useRoute()
const tenantCode = computed(() => window.localStorage.getItem('fms_tenant') || 'demo')
const loading = ref(false)
const apiError = ref('')
const rows = ref<LedgerBalanceRow[]>([])
const accountingPeriods = ref<LedgerFilterPeriod[]>([])
const dimensionTypes = ref<LedgerFilterDimension[]>([])
const summary = ref<LedgerSummary | null>(null)
const { page: queryPage, begin: beginPage } = useLedgerQueryPage(() => {
  rows.value = []; summary.value = null; loading.value = false
})

const filters = reactive({
  subjectLevel: 'ALL' as 'ALL' | 'FIRST' | 'LEAF',
  subjectCodeFrom: '',
  subjectCodeTo: '',
  balanceDirection: '' as '' | 'DEBIT' | 'CREDIT',
  includeUnposted: false,
  year: currentYear,
  startMonth: 0,
  endMonth: 0,
  rangePreset: 'MONTH',
  keyword: '',
  dimensionCode: '',
  dimensionValueCode: '',
  auxiliaryTarget: ''
})

const yearOptions = computed(() => [currentYear, currentYear - 1, currentYear - 2])
const periodOptions = computed(() => buildLedgerPeriodOptions(accountingPeriods.value))
const selectablePeriods = computed(() => periodOptions.value.filter((period) => period.value > 0))
const filteredRows = computed(() => rows.value)
const formattedDifference = computed(() => {
  const difference = queryPage.value?.rangeTotals?.periodDifference
  const displayed = formatMoney(difference)
  if (queryPage.value?.isTrial && displayed === '0.00' && typeof difference === 'string' && /[1-9]/.test(difference)) {
    return `${displayed}（原值 ${difference}）`
  }
  return displayed
})

function balanceFilter() {
  return {
    subjectLevel: filters.subjectLevel,
    subjectCodeFrom: filters.subjectCodeFrom || undefined,
    subjectCodeTo: filters.subjectCodeTo || undefined,
    balanceDirection: filters.balanceDirection || undefined
  }
}

async function loadDimensions() {
  if (!hasStoredPermission('ledger:auxiliary_view')) {
    dimensionTypes.value = []
    return
  }
  dimensionTypes.value = (await listLedgerDimensions('trial-balance', tenantCode.value, filters.year)).dimensions.filter((dimension) => dimension.enabled)
}

async function loadPeriods() {
  const result = await listLedgerPeriods('trial-balance', tenantCode.value, filters.year)
  accountingPeriods.value = result.periods
  const current = result.periods.find(period => period.current && period.status !== '停用')
  if (!selectablePeriods.value.some((period) => period.value === filters.startMonth)) {
    filters.startMonth = current?.month || 0
  }
  if (!selectablePeriods.value.some((period) => period.value === filters.endMonth)) {
    filters.endMonth = current?.month || 0
  }
}

function applyRangePreset() {
  if (filters.rangePreset === 'YEAR') {
    filters.startMonth = selectablePeriods.value[0]?.value || 1
    filters.endMonth = selectablePeriods.value.at(-1)?.value || 12
  } else if (filters.rangePreset === 'QUARTER') {
    const end = Math.ceil(filters.endMonth / 3) * 3
    filters.startMonth = Math.max(1, end - 2)
    filters.endMonth = end
  } else if (filters.rangePreset === 'MONTH') {
    filters.endMonth = filters.startMonth
  }
}

function handleDimensionChange() {
  filters.dimensionValueCode = ''
  filters.auxiliaryTarget = ''
}

async function resetFilters() {
  filters.subjectLevel = 'ALL'
  filters.subjectCodeFrom = ''
  filters.subjectCodeTo = ''
  filters.balanceDirection = ''
  filters.includeUnposted = false
  filters.year = currentYear
  filters.startMonth = 0
  filters.endMonth = 0
  filters.rangePreset = 'MONTH'
  filters.keyword = ''
  filters.dimensionCode = ''
  handleDimensionChange()
  await loadData()
}

async function loadData(pageNo = 1, restore?: LedgerPageRequest) {
  const previous = queryPage.value
  const pending = beginPage(pageNo)
  loading.value = true
  apiError.value = ''
  try {
    let result: TrialBalanceResult
    if (restore) {
      result = await getLedgerSnapshot('trial-balance', restore)
    } else if (previous && (pageNo > 1)) {
      result = await getLedgerSnapshot('trial-balance', {
        querySnapshotRef: previous.querySnapshotRef, queryDigest: previous.queryDigest, pageNo
      })
    } else {
      await loadPeriods()
      if (!filters.startMonth || !filters.endMonth) {
        apiError.value = '本年度未找到当前会计期间，请选择已创建的起止期间。'
        return
      }
      if (filters.startMonth > filters.endMonth) {
        ElMessage.warning('起始期间不能晚于结束期间')
        rows.value = []
        return
      }
      result = await getTrialBalance(tenantCode.value, filters.year, 0, {
        ...balanceFilter(),
        includeUnposted: filters.includeUnposted,
        ...ledgerAuxiliaryParameters(filters), keyword: filters.keyword || undefined,
        startMonth: filters.startMonth, endMonth: filters.endMonth, ...pending.params
      })
    }
    if (!pending.accept(result)) return
    rows.value = result.rows
    summary.value = result.summary
  } catch (error) {
    if (!pending.current()) return
    pending.reject()
    apiError.value = getApiErrorMessage(error, '科目余额表加载失败，请检查后端服务和账簿权限。')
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
      ledgerType: 'trial-balance',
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
    const printed = await recordLedgerPrint<LedgerBalanceRow>({
      querySnapshotRef: snapshot.querySnapshotRef, queryDigest: snapshot.queryDigest,
      ledgerType: 'trial-balance'
    })
    if (queryPage.value !== snapshot) return
    rows.value = printed.rows
    try { await nextTick(); if (queryPage.value === snapshot) window.print() } finally { if (queryPage.value === snapshot) rows.value = originalRows }
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '打印权限校验或审计记录失败'))
  }
}

function openGeneralLedger(row: LedgerBalanceRow) {
  const page = queryPage.value
  if (!page || !row.sourceRowKey) { ElMessage.warning('请重新查询后穿透'); return }
  rememberLedgerPage(page, filters)
  void router.push({
    path: '/ledger-general',
    query: {
      parentQuerySnapshotRef: page.querySnapshotRef, parentQueryDigest: page.queryDigest, sourceRowKey: row.sourceRowKey,
      year: page.businessYear || String(filters.year), subjectCode: row.subjectCode,
      includeUnposted: String(page.isTrial)
    }
  })
}

onMounted(async () => {
  if (route.query.year) filters.year = Number(route.query.year)
  if (route.query.startMonth || route.query.month) filters.startMonth = Number(route.query.startMonth || route.query.month)
  if (route.query.endMonth || route.query.month) filters.endMonth = Number(route.query.endMonth || route.query.month)
  if (route.query.subjectCode) filters.keyword = String(route.query.subjectCode)
  const restore = restoreLedgerPage(filters)
  await loadDimensions()
  await loadData(restore?.pageNo || 1, restore)
})
</script>
