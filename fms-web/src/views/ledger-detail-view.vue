<template>
  <section class="page-stack">
    <div class="page-header">
      <div>
        <h2>明细账</h2>
      </div>
      <div class="header-actions">
        <el-button v-if="parentSelection" @click="router.back()">返回总账</el-button>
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

    <el-alert v-if="parentSelection && queryPage" type="info" :closable="false"
      :title="`原查询范围：${queryPage.startDate} 至 ${queryPage.endDate}`" />
    <el-form class="filter-bar" :inline="true" :model="filters" :disabled="Boolean(parentSelection)">
      <el-form-item label="年度">
        <el-select v-model="filters.year" class="filter-select" @change="handleYearChange">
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
          <el-option v-for="period in selectablePeriods" :key="period.value" :label="period.label" :value="period.value" />
        </el-select>
      </el-form-item>
      <el-form-item label="结束期间">
        <el-select v-model="filters.endMonth" class="filter-select">
          <el-option v-for="period in selectablePeriods" :key="period.value" :label="period.label" :value="period.value" />
        </el-select>
      </el-form-item>
      <el-form-item label="科目">
        <el-select v-model="filters.subjectCode" class="form-control" filterable clearable placeholder="全部科目">
          <el-option
            v-for="subject in subjectOptions"
            :key="subject.subjectCode"
            :label="`${subject.subjectCode} ${subject.subjectName}`"
            :value="subject.subjectCode"
          />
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
          class="filter-select" ledger-type="detail" :tenant-code="tenantCode" :year="filters.year"
          :dimension-code="filters.dimensionCode" :disabled="Boolean(parentSelection)" />
      </el-form-item>
      <el-form-item label="起始日期">
        <el-date-picker v-model="filters.startDate" type="date" value-format="YYYY-MM-DD" placeholder="起始日期" aria-label="起始日期" clearable />
      </el-form-item>
      <el-form-item label="结束日期">
        <el-date-picker v-model="filters.endDate" type="date" value-format="YYYY-MM-DD" placeholder="结束日期" aria-label="结束日期" clearable />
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

    <el-table v-loading="loading" :data="rows" border row-key="entryId" empty-text="暂无明细账数据">
      <el-table-column prop="voucherDate" label="凭证日期" width="120" />
      <el-table-column label="内部编号" width="160">
        <template #default="{ row }">
          <el-button v-if="hasStoredPermission('ledger:voucher.drill')" link type="primary" @click="openVoucherDetail(row)">{{ row.internalNo }}</el-button>
          <span v-else>{{ row.internalNo }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="formalNo" label="正式编号" width="160">
        <template #default="{ row }">
          <template v-if="row.formalNo">
            <el-button v-if="hasStoredPermission('ledger:voucher.drill')" link type="primary" @click="openVoucherDetail(row)">{{ row.formalNo }}</el-button>
            <span v-else>{{ row.formalNo }}</span>
          </template>
          <span v-else>未记账</span>
        </template>
      </el-table-column>
      <el-table-column v-if="queryPage?.isTrial" prop="voucherStatus" label="凭证状态" width="105" />
      <el-table-column label="科目" min-width="150">
        <template #default="{ row }">{{ row.subjectCode }} {{ row.subjectName }}</template>
      </el-table-column>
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

    <LedgerVoucherDetail ref="voucherDetail" ledger-type="detail" :snapshot="queryPage" />
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import LedgerVoucherDetail from './ledger-voucher-detail.vue'
import { ElMessage } from 'element-plus'
import {
  getLedgerSnapshot,
  type LedgerPageRequest,
  type DetailLedgerResult,
  getApiErrorMessage,
  exportLedger,
  getDetailLedger,
  recordLedgerPrint,
  listLedgerPeriods,
  listLedgerSubjects,
  listLedgerDimensions,
  type LedgerFilterSubject,
  type LedgerFilterPeriod,
  type LedgerFilterDimension,
  type LedgerEntryRow
} from '../api/p1'
import { downloadFile } from '../utils/download'
import { buildLedgerPeriodOptions } from '../utils/ledger-period-options'
import { formatLedgerAmount as formatMoney, ledgerPrintGuard } from '../utils/ledger-print'
import { useLedgerQueryPage, restoreLedgerPage, ledgerParentSelection, ledgerAuxiliaryParameters } from '../utils/ledger-query-page'
import LedgerAuxiliaryTarget from './ledger-auxiliary-target.vue'
import { hasStoredPermission } from '../utils/stored-permission'

const currentYear = Number(new Intl.DateTimeFormat('en', { timeZone: 'Asia/Shanghai', year: 'numeric' }).format(new Date()))
const route = useRoute()
const parentSelection = ledgerParentSelection(route.query)
const router = useRouter()
const tenantCode = computed(() => window.localStorage.getItem('fms_tenant') || 'demo')
const loading = ref(false)
const apiError = ref('')
const rows = ref<LedgerEntryRow[]>([])
const accountingPeriods = ref<LedgerFilterPeriod[]>([])
const subjects = ref<LedgerFilterSubject[]>([])
let subjectsYear: number | null = null
let subjectsTenant: string | null = null
const dimensionTypes = ref<LedgerFilterDimension[]>([])
const voucherDetail = ref<InstanceType<typeof LedgerVoucherDetail> | null>(null)
const { page: queryPage, begin: beginPage } = useLedgerQueryPage(() => {
  rows.value = []; loading.value = false
})

const filters = reactive({
  startDate: (typeof route.query.startDate === 'string' ? route.query.startDate : '') as string | null,
  endDate: (typeof route.query.endDate === 'string' ? route.query.endDate : '') as string | null,
  includeUnposted: route.query.includeUnposted === 'true',
  year: Number(route.query.year || currentYear),
  startMonth: Number(route.query.startMonth || route.query.month || 1),
  endMonth: Number(route.query.endMonth || route.query.month || 1),
  rangePreset: 'MONTH',
  subjectCode: String(route.query.subjectCode || ''),
  dimensionCode: typeof route.query.dimensionCode === 'string' ? route.query.dimensionCode : '',
  dimensionValueCode: typeof route.query.dimensionValueCode === 'string' ? route.query.dimensionValueCode : '',
  auxiliaryTarget: ''
})

const yearOptions = computed(() => [currentYear, currentYear - 1, currentYear - 2])
const periodOptions = computed(() => buildLedgerPeriodOptions(accountingPeriods.value))
const selectablePeriods = computed(() => periodOptions.value.filter((period) => period.value > 0))
const subjectOptions = computed(() => subjects.value)

function dateFilter() {
  return { startDate: filters.startDate || undefined, endDate: filters.endDate || undefined }
}

async function loadDimensions() {
  if (!hasStoredPermission('ledger:auxiliary_view')) {
    dimensionTypes.value = []
    return
  }
  dimensionTypes.value = (await listLedgerDimensions('detail', tenantCode.value, filters.year)).dimensions.filter((dimension) => dimension.enabled)
}

async function loadPeriods() {
  const result = await listLedgerPeriods('detail', tenantCode.value, filters.year)
  accountingPeriods.value = result.periods
  if (!selectablePeriods.value.some((period) => period.value === filters.startMonth)) {
    filters.startMonth = selectablePeriods.value[0]?.value || 1
  }
  if (!selectablePeriods.value.some((period) => period.value === filters.endMonth)) {
    filters.endMonth = selectablePeriods.value.at(-1)?.value || filters.startMonth
  }
}

function applyRangePreset() {
  if (filters.rangePreset === 'YEAR') {
    filters.startMonth = selectablePeriods.value[0]?.value || 1
    filters.endMonth = selectablePeriods.value.at(-1)?.value || 12
  } else if (filters.rangePreset === 'QUARTER') {
    const quarterEnd = Math.ceil(filters.endMonth / 3) * 3
    filters.startMonth = Math.max(1, quarterEnd - 2)
    filters.endMonth = quarterEnd
  } else if (filters.rangePreset === 'MONTH') {
    filters.endMonth = filters.startMonth
  }
}

function handleDimensionChange() {
  filters.dimensionValueCode = ''
  filters.auxiliaryTarget = ''
}

async function loadSubjects() {
  const year = filters.year
  const tenant = tenantCode.value
  const result = await listLedgerSubjects('detail', tenant, year)
  if (year !== filters.year || tenant !== tenantCode.value) return
  subjectsYear = year
  subjectsTenant = tenant
  subjects.value = result.subjects
}

function subjectSelection() {
  if (!filters.subjectCode) return {}
  if (subjectsYear !== filters.year || subjectsTenant !== tenantCode.value) {
    throw new Error('科目选项已变化，请重新查询')
  }
  const subjectId = subjects.value.find(subject => subject.subjectCode === filters.subjectCode)?.subjectId
  return subjectId ? { subjectId } : { subjectCode: filters.subjectCode }
}

async function handleYearChange() {
  await Promise.all([loadSubjects(), loadPeriods(), loadDimensions()])
}

async function resetFilters() {
  filters.startDate = ''
  filters.endDate = ''
  filters.includeUnposted = false
  filters.year = currentYear
  filters.startMonth = 1
  filters.endMonth = 1
  filters.rangePreset = 'MONTH'
  filters.subjectCode = ''
  filters.dimensionCode = ''
  handleDimensionChange()
  await loadSubjects()
  await loadData()
}

async function loadData(pageNo = 1, restore?: LedgerPageRequest) {
  const previous = queryPage.value
  const pending = beginPage(pageNo)
  loading.value = true
  apiError.value = ''
  try {
    let result: DetailLedgerResult
    if (restore) {
      result = await getLedgerSnapshot('detail', restore)
    } else if (previous && (pageNo > 1 || parentSelection)) {
      result = await getLedgerSnapshot('detail', {
        querySnapshotRef: previous.querySnapshotRef, queryDigest: previous.queryDigest, pageNo
      })
    } else if (parentSelection) {
      result = await getLedgerSnapshot('detail', parentSelection)
    } else {
      await Promise.all([loadPeriods(), filters.subjectCode && (subjectsYear !== filters.year || subjectsTenant !== tenantCode.value)
        ? loadSubjects() : Promise.resolve()])
      if (filters.startMonth > filters.endMonth) {
        ElMessage.warning('起始期间不能晚于结束期间')
        rows.value = []
        return
      }
      if (!pending.current()) return
      const selection = subjectSelection()
      result = await getDetailLedger(tenantCode.value, filters.year, 0, selection.subjectCode || '', {
        subjectId: selection.subjectId,
        ...dateFilter(),
        includeUnposted: filters.includeUnposted,
        ...ledgerAuxiliaryParameters(filters), startMonth: filters.startMonth, endMonth: filters.endMonth, ...pending.params
      })
    }
    if (!pending.accept(result)) return
    rows.value = result.rows
  } catch (error) {
    if (!pending.current()) return
    pending.reject()
    apiError.value = getApiErrorMessage(error, '明细账加载失败，请检查后端服务和账簿权限。')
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
      ledgerType: 'detail',
      format
    }))
    ElMessage.success(`导出文件已保存：${fileName}`)
  } catch (error) {
    if ((error as Error).name !== 'AbortError') ElMessage.error(getApiErrorMessage(error, '导出账簿失败'))
  }
}

async function printPage() {
  const guard = ledgerPrintGuard(rows.value)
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
      ledgerType: 'detail'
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
  const restore = restoreLedgerPage(filters)
  if (!parentSelection) await Promise.all([loadSubjects(), loadDimensions()])
  await loadData(restore?.pageNo || 1, restore)
})
</script>
