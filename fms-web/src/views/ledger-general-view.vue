<template>
  <section class="page-stack">
    <div class="page-header">
      <div>
        <h2>{{ ledgerTitle }}</h2>
        <p>按会计期间汇总指定科目的期初、本期发生额和期末余额。</p>
      </div>
      <div class="header-actions">
        <el-button v-if="parentSelection" @click="router.back()">返回余额表</el-button>
        <el-dropdown v-if="hasStoredPermission('ledger:export')" @command="handleExport">
          <el-button>导出</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="xlsx">导出 Excel</el-dropdown-item>
              <el-dropdown-item command="csv">导出 CSV</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button @click="openColumnSettings">表格设置</el-button>
        <el-button v-if="hasStoredPermission('ledger:print')" @click="printPage">打印</el-button>
        <el-button @click="loadData()">刷新</el-button>
      </div>
    </div>

    <el-alert v-if="apiError" class="page-alert" type="error" show-icon :closable="false" :title="apiError" />

    <el-alert v-if="parentSelection && queryPage" type="info" :closable="false"
      :title="`原查询范围：${queryPage.startDate} 至 ${queryPage.endDate}`" />
    <el-form class="filter-bar" :inline="true" :model="filters" :disabled="Boolean(parentSelection)">
      <el-form-item label="年度">
        <el-select v-model="filters.year" class="filter-select" @change="handleYearChange">
          <el-option v-for="year in yearOptions" :key="year" :label="`${year}年`" :value="year" />
        </el-select>
      </el-form-item>
      <el-form-item label="起始期间">
        <el-select v-model="filters.startMonth" class="filter-select">
          <el-option v-for="period in periodOptions" :key="period.value" :label="period.label" :value="period.value" />
        </el-select>
      </el-form-item>
      <el-form-item label="结束期间">
        <el-select v-model="filters.endMonth" class="filter-select">
          <el-option v-for="period in periodOptions" :key="period.value" :label="period.label" :value="period.value" />
        </el-select>
      </el-form-item>
      <el-form-item label="科目">
        <el-select v-model="filters.subjectCode" class="form-control" filterable clearable placeholder="全部科目" @change="filters.subjectKeyword = ''">
          <el-option
            v-for="subject in subjectOptions"
            :key="subject.subjectCode"
            :label="`${subject.subjectCode} ${subject.subjectName}`"
            :value="subject.subjectCode"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="科目关键词">
        <el-input v-model.trim="filters.subjectKeyword" class="form-control" clearable placeholder="科目编码或名称" @input="filters.subjectCode = ''" />
      </el-form-item>
      <el-form-item label="科目级次">
        <el-select v-model="filters.subjectLevel" class="filter-select">
          <el-option label="全部" value="全部" />
          <el-option label="一级" value="1" />
          <el-option label="二级" value="2" />
          <el-option label="三级" value="3" />
          <el-option label="四级" value="4" />
          <el-option label="末级" value="末级" />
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
          class="filter-select" ledger-type="general" :tenant-code="tenantCode" :year="filters.year"
          :dimension-code="filters.dimensionCode" :disabled="Boolean(parentSelection)" />
      </el-form-item>
      <el-form-item label="查询口径">
        <el-select v-model="filters.includeUnposted" class="filter-select">
          <el-option label="正式口径" :value="false" />
          <el-option v-if="hasStoredPermission('ledger:unposted.view')" label="非正式口径（用于查询和试算）" :value="true" />
        </el-select>
      </el-form-item>
      <el-form-item label="显示设置">
        <div class="display-settings">
          <el-checkbox data-testid="general-ledger-show-child" v-model="filters.showChildLedgers">显示下级科目总账</el-checkbox>
        <el-checkbox v-model="filters.showFullName">显示科目全称</el-checkbox>
        <el-checkbox v-model="filters.showDisabledSubjects">显示禁用科目</el-checkbox>
        <el-checkbox v-model="filters.hideZero">零余额且无发生不显示</el-checkbox>
        </div>
      </el-form-item>
      <el-form-item class="filter-actions">
        <el-button @click="resetFilters">重置</el-button>
        <el-button type="primary" @click="loadData()">查询</el-button>
      </el-form-item>
    </el-form>

    <p class="ledger-format-note">本页按金额式展示。</p>
    <el-alert class="page-alert" type="info" show-icon :closable="false" :title="basisLabel" />
    <p v-if="queryPage?.detailStartPeriod">系统明细账起始期间：{{ queryPage.detailStartPeriod }}</p>

    <el-table v-loading="loading" :data="rows" border empty-text="暂无总账数据">
      <el-table-column v-if="isColumnVisible('year')" prop="year" label="年度" width="100" />
      <el-table-column v-if="isColumnVisible('period')" prop="month" label="期间" width="100">
        <template #default="{ row }">
          <el-button v-if="hasStoredPermission('ledger:detail_view')" link type="primary" @click="openDetailLedger(row)">{{ row.month }}月</el-button>
          <span v-else>{{ row.month }}月</span>
        </template>
      </el-table-column>
      <el-table-column v-if="isColumnVisible('subject')" label="科目" min-width="180">
        <template #default="{ row }">{{ row.subjectCode || filters.subjectCode }} {{ row.subjectName || subjectName }}</template>
      </el-table-column>
      <el-table-column v-if="isColumnVisible('opening')" label="期初余额" align="right" min-width="150">
        <template #default="{ row }">{{ row.openingDirection }} {{ formatMoney(row.openingBalance) }}</template>
      </el-table-column>
      <el-table-column v-if="isColumnVisible('periodDebit')" label="本期借方" align="right">
        <template #default="{ row }">{{ formatMoney(row.periodDebit) }}</template>
      </el-table-column>
      <el-table-column v-if="isColumnVisible('periodCredit')" label="本期贷方" align="right">
        <template #default="{ row }">{{ formatMoney(row.periodCredit) }}</template>
      </el-table-column>
      <el-table-column v-if="isColumnVisible('yearDebit')" label="本年累计借方" align="right" min-width="130">
        <template #default="{ row }">{{ formatMoney(row.yearDebit) }}</template>
      </el-table-column>
      <el-table-column v-if="isColumnVisible('yearCredit')" label="本年累计贷方" align="right" min-width="130">
        <template #default="{ row }">{{ formatMoney(row.yearCredit) }}</template>
      </el-table-column>
      <el-table-column v-if="isColumnVisible('closing')" label="期末余额" align="right" min-width="150">
        <template #default="{ row }">{{ row.closingDirection }} {{ formatMoney(row.closingBalance) }}</template>
      </el-table-column>
    </el-table>
    <div v-if="queryPage" class="summary-grid four-columns">
      <div class="summary-item"><span>查询范围借方发生额</span><strong>{{ formatMoney(queryPage.rangeTotals?.periodDebit) }}</strong></div>
      <div class="summary-item"><span>查询范围贷方发生额</span><strong>{{ formatMoney(queryPage.rangeTotals?.periodCredit) }}</strong></div>
      <div class="summary-item"><span>期末余额</span><strong>{{ queryPage.rangeTotals?.closingDirection }} {{ formatMoney(queryPage.rangeTotals?.closingBalance) }}</strong></div>
      <div class="summary-item"><span>本年累计借方／贷方</span><strong>{{ formatMoney(queryPage.rangeTotals?.yearDebit) }}／{{ formatMoney(queryPage.rangeTotals?.yearCredit) }}</strong></div>
    </div>
    <el-alert v-if="queryPage?.scopeCompleteness !== 'COMPLETE' && queryPage" :title="queryPage.missingRanges.map(item => item.message).join('；')" type="warning" :closable="false" />
    <el-pagination v-if="queryPage" :current-page="queryPage.pageNo" :page-size="queryPage.pageSize" :total="Number(queryPage.totalCount)"
      layout="total, prev, pager, next" :disabled="loading" @current-change="loadData" />

    <el-dialog v-model="columnSettingsVisible" title="总账表格设置" width="460px">
      <p class="dialog-hint">可选择显示或隐藏字段；“期间”保留为下钻入口。</p>
      <el-checkbox-group v-model="draftVisibleColumns" class="column-setting-list">
        <el-checkbox
          v-for="column in generalLedgerColumnOptions"
          :key="column.key"
          :label="column.key"
          :disabled="column.key === 'period'"
        >
          {{ column.label }}
        </el-checkbox>
      </el-checkbox-group>
      <template #footer>
        <el-button @click="resetColumnSettings">恢复默认</el-button>
        <el-button @click="columnSettingsVisible = false">取消</el-button>
        <el-button type="primary" @click="saveColumnSettings">确定</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  getLedgerSnapshot,
  type LedgerPageRequest,
  type GeneralLedgerResult,
  getApiErrorMessage,
  exportLedger,
  getGeneralLedger,
  recordLedgerPrint,
  listLedgerPeriods,
  listLedgerSubjects,
  listLedgerDimensions,
  type LedgerFilterPeriod,
  type LedgerFilterSubject,
  type LedgerGeneralFilter,
  type LedgerFilterDimension,
  type GeneralLedgerRow
} from '../api/p1'
import { downloadFile } from '../utils/download'
import { generalLedgerBasisLabel, generalLedgerQueryOptions } from '../utils/general-ledger-basis'
import { defaultGeneralLedgerColumns, normalizeGeneralLedgerColumns, type GeneralLedgerColumnKey } from '../utils/general-ledger-columns'
import { generalLedgerSubjectTitle } from '../utils/general-ledger-subject-name'
import { filterGeneralLedgerSubjects } from '../utils/general-ledger-subject-options'
import { buildLedgerPeriodOptions } from '../utils/ledger-period-options'
import { formatLedgerAmount as formatMoney, ledgerPrintGuard } from '../utils/ledger-print'
import { useLedgerQueryPage, restoreLedgerPage, rememberLedgerPage, ledgerParentSelection, ledgerAuxiliaryParameters } from '../utils/ledger-query-page'
import LedgerAuxiliaryTarget from './ledger-auxiliary-target.vue'
import { hasStoredPermission } from '../utils/stored-permission'

const currentYear = Number(new Intl.DateTimeFormat('en', { timeZone: 'Asia/Shanghai', year: 'numeric' }).format(new Date()))
const route = useRoute()
const parentSelection = ledgerParentSelection(route.query)
const router = useRouter()
const tenantCode = computed(() => window.localStorage.getItem('fms_tenant') || 'demo')
const loading = ref(false)
const apiError = ref('')
const rows = ref<GeneralLedgerRow[]>([])
const subjectName = ref('')
const ledgerTitle = ref('总账')
const { page: queryPage, begin: beginPage } = useLedgerQueryPage(() => {
  rows.value = []; loading.value = false; subjectName.value = ''; ledgerTitle.value = '总账'
})
const accountingPeriods = ref<LedgerFilterPeriod[]>([])
const subjects = ref<LedgerFilterSubject[]>([])
let subjectsYear: number | null = null
let subjectsTenant: string | null = null
const dimensionTypes = ref<LedgerFilterDimension[]>([])
const columnSettingsVisible = ref(false)
const visibleColumns = ref<GeneralLedgerColumnKey[]>(defaultGeneralLedgerColumns())
const draftVisibleColumns = ref<GeneralLedgerColumnKey[]>(defaultGeneralLedgerColumns())

const filters = reactive({
  year: Number(route.query.year || currentYear),
  startMonth: Number(route.query.startMonth || route.query.month || 0),
  endMonth: Number(route.query.endMonth || route.query.month || 0),
  subjectCode: String(route.query.subjectCode || ''),
  subjectKeyword: typeof route.query.subjectKeyword === 'string' ? route.query.subjectKeyword : '',
  hideZero: route.query.hideZero === 'true',
  includeUnposted: route.query.includeUnposted === 'true',
  showFullName: route.query.showFullName === 'true',
  showDisabledSubjects: route.query.showDisabledSubjects === 'true',
  showChildLedgers: route.query.showChildLedgers === 'true',
  subjectLevel: String(route.query.subjectLevel || '全部'),
  dimensionCode: typeof route.query.dimensionCode === 'string' ? route.query.dimensionCode : '',
  dimensionValueCode: typeof route.query.dimensionValueCode === 'string' ? route.query.dimensionValueCode : '',
  auxiliaryTarget: ''
})

const basisLabel = computed(() => generalLedgerBasisLabel(queryPage.value?.isTrial ?? filters.includeUnposted))

const yearOptions = computed(() => [currentYear, currentYear - 1, currentYear - 2])
const periodOptions = computed(() => buildLedgerPeriodOptions(accountingPeriods.value))
const subjectOptions = computed(() => filterGeneralLedgerSubjects(subjects.value, filters.subjectLevel, filters.showDisabledSubjects, false))
const generalLedgerColumnOptions: Array<{ key: GeneralLedgerColumnKey; label: string }> = [
  { key: 'year', label: '年度' },
  { key: 'period', label: '期间' },
  { key: 'subject', label: '科目' },
  { key: 'opening', label: '期初余额' },
  { key: 'periodDebit', label: '本期借方' },
  { key: 'periodCredit', label: '本期贷方' },
  { key: 'yearDebit', label: '本年累计借方' },
  { key: 'yearCredit', label: '本年累计贷方' },
  { key: 'closing', label: '期末余额' }
]

function generalLedgerColumnStorageKey() {
  return `fms_general_ledger_columns_${tenantCode.value}_${filters.year}`
}

function isColumnVisible(key: GeneralLedgerColumnKey) {
  return visibleColumns.value.includes(key)
}

function loadColumnSettings() {
  try {
    const saved = window.localStorage.getItem(generalLedgerColumnStorageKey())
    const columns = saved ? normalizeGeneralLedgerColumns(JSON.parse(saved)) : defaultGeneralLedgerColumns()
    visibleColumns.value = columns
    draftVisibleColumns.value = [...columns]
  } catch {
    visibleColumns.value = defaultGeneralLedgerColumns()
    draftVisibleColumns.value = defaultGeneralLedgerColumns()
  }
}

function resetColumnSettings() {
  draftVisibleColumns.value = defaultGeneralLedgerColumns()
}

function saveColumnSettings() {
  const columns = normalizeGeneralLedgerColumns(draftVisibleColumns.value)
  visibleColumns.value = columns
  draftVisibleColumns.value = [...columns]
  window.localStorage.setItem(generalLedgerColumnStorageKey(), JSON.stringify(columns))
  columnSettingsVisible.value = false
  ElMessage.success('表格字段设置已保存')
}

function openColumnSettings() {
  draftVisibleColumns.value = [...visibleColumns.value]
  columnSettingsVisible.value = true
}

function generalFilters(): LedgerGeneralFilter {
  const level = /^\d+$/.test(filters.subjectLevel) ? Number(filters.subjectLevel) : undefined
  return {
    subjectKeyword: filters.subjectKeyword || undefined,
    levelFrom: level, levelTo: level,
    subjectLevel: filters.subjectLevel === '末级' ? 'LEAF' : 'ALL',
    showFullName: filters.showFullName,
    showDisabled: filters.showDisabledSubjects,
    hideZero: filters.hideZero
  }
}

async function loadDimensions() {
  if (!hasStoredPermission('ledger:auxiliary_view')) {
    dimensionTypes.value = []
    return
  }
  dimensionTypes.value = (await listLedgerDimensions('general', tenantCode.value, filters.year)).dimensions.filter((dimension) => dimension.enabled)
}

function handleDimensionChange() {
  filters.dimensionValueCode = ''
  filters.auxiliaryTarget = ''
}

async function loadSubjects() {
  const year = filters.year
  const tenant = tenantCode.value
  const result = await listLedgerSubjects('general', tenant, year)
  if (year !== filters.year || tenant !== tenantCode.value) return
  subjectsYear = year
  subjectsTenant = tenant
  subjects.value = result.subjects
}

function subjectSelection() {
  if (subjectsYear !== filters.year || subjectsTenant !== tenantCode.value) {
    throw new Error('科目选项已变化，请重新查询')
  }
  const subjectId = subjects.value.find(subject => subject.subjectCode === filters.subjectCode)?.subjectId
  return subjectId ? { subjectId } : { subjectCode: filters.subjectCode || undefined }
}

async function handleYearChange() {
  await Promise.all([loadSubjects(), loadPeriods(), loadDimensions()])
  loadColumnSettings()
}

async function loadPeriods() {
  const result = await listLedgerPeriods('general', tenantCode.value, filters.year)
  accountingPeriods.value = result.periods
  const availableMonths = accountingPeriods.value.filter((period) => period.status !== '停用').map((period) => period.month)
  if (filters.startMonth !== 0 && !availableMonths.includes(filters.startMonth)) {
    filters.startMonth = 0
  }
  if (filters.endMonth !== 0 && !availableMonths.includes(filters.endMonth)) {
    filters.endMonth = 0
  }
}

async function resetFilters() {
  filters.year = currentYear
  filters.startMonth = 0
  filters.endMonth = 0
  filters.subjectCode = ''
  filters.subjectKeyword = ''
  filters.hideZero = false
  filters.includeUnposted = false
  filters.showFullName = false
  filters.showDisabledSubjects = false
  filters.showChildLedgers = false
  filters.subjectLevel = '全部'
  filters.dimensionCode = ''
  handleDimensionChange()
  await loadSubjects()
  await loadData()
}

function validatePeriodRange() {
  if (filters.startMonth && filters.endMonth && filters.startMonth > filters.endMonth) {
    ElMessage.warning('起始期间不能晚于结束期间')
    return false
  }
  return true
}

async function loadData(pageNo = 1, restore?: LedgerPageRequest) {
  const previous = queryPage.value
  const pending = beginPage(pageNo)
  loading.value = true
  apiError.value = ''
  try {
    let result: GeneralLedgerResult
    if (restore) {
      result = await getLedgerSnapshot('general', restore)
    } else if (previous && (pageNo > 1 || parentSelection)) {
      result = await getLedgerSnapshot('general', {
        querySnapshotRef: previous.querySnapshotRef, queryDigest: previous.queryDigest, pageNo
      })
    } else if (parentSelection) {
      result = await getLedgerSnapshot('general', parentSelection)
    } else {
      if (!validatePeriodRange()) return
      await Promise.all([loadPeriods(), subjectsYear !== filters.year || subjectsTenant !== tenantCode.value ? loadSubjects() : Promise.resolve()])
      if (!pending.current()) return
      const selection = subjectSelection()
      result = await getGeneralLedger(tenantCode.value, filters.year, 0, selection.subjectCode || '', {
        subjectId: selection.subjectId,
        ...generalLedgerQueryOptions(filters.includeUnposted),
        ...ledgerAuxiliaryParameters(filters),
        startMonth: filters.startMonth || undefined,
        endMonth: filters.endMonth || undefined,
        ...generalFilters(), showChildLedgers: filters.showChildLedgers,
        ...pending.params
      })
    }
    if (!pending.accept(result)) return
    rows.value = result.rows
    subjectName.value = result.subjectName
    ledgerTitle.value = result.subjectCode && subjects.value.length
      ? generalLedgerSubjectTitle(subjects.value, result.subjectCode)
      : (result.subjectName ? `${result.subjectName}总账` : '总账')
  } catch (error) {
    if (!pending.current()) return
    pending.reject()
    apiError.value = getApiErrorMessage(error, '总账加载失败，请检查后端服务和账簿权限。')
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
      ledgerType: 'general',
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
    const printed = await recordLedgerPrint<GeneralLedgerRow>({
      querySnapshotRef: snapshot.querySnapshotRef, queryDigest: snapshot.queryDigest,
      ledgerType: 'general'
    })
    if (queryPage.value !== snapshot) return
    rows.value = printed.rows
    try { await nextTick(); if (queryPage.value === snapshot) window.print() } finally { if (queryPage.value === snapshot) rows.value = originalRows }
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '打印权限校验或审计记录失败'))
  }
}

function openDetailLedger(row: GeneralLedgerRow) {
  const page = queryPage.value
  if (!page || !row.sourceRowKey) { ElMessage.warning('请重新查询后穿透'); return }
  rememberLedgerPage(page, filters)
  void router.push({
    path: '/ledger-detail',
    query: {
      parentQuerySnapshotRef: page.querySnapshotRef, parentQueryDigest: page.queryDigest, sourceRowKey: row.sourceRowKey,
      year: page.businessYear || String(filters.year), subjectCode: row.subjectCode,
      startMonth: String(row.month), endMonth: String(row.month),
      includeUnposted: String(page.isTrial)
    }
  })
}

onMounted(async () => {
  const restore = restoreLedgerPage(filters)
  if (!parentSelection) await Promise.all([loadSubjects(), loadDimensions()])
  loadColumnSettings()
  await loadData(restore?.pageNo || 1, restore)
})
</script>
