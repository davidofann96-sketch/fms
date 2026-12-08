<template>
  <section class="page-stack asset-report-page">
    <div class="page-header">
      <div>
        <h2>资产报表</h2>
        <p>查看固定资产清单、折旧明细、变动、逾龄、分类汇总和部门统计。</p>
      </div>
      <div class="header-actions">
        <el-dropdown trigger="click" @command="runExport">
          <el-button>导出<el-icon class="el-icon--right"><ArrowDown /></el-icon></el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="xlsx">Excel</el-dropdown-item>
              <el-dropdown-item command="csv">CSV</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button @click="printReport">打印</el-button>
      </div>
    </div>

    <el-form class="filter-bar" :inline="true" label-width="72px">
      <el-form-item label="报表类型">
        <el-select v-model="filters.type" class="wide-select" @change="loadReport">
          <el-option v-for="item in reportTypes" :key="item.value" :label="item.label" :value="item.value" />
        </el-select>
      </el-form-item>
      <el-form-item v-if="needsPeriod" label="年度">
        <el-select v-model="filters.year" class="year-select">
          <el-option v-for="year in yearOptions" :key="year" :label="`${year}年`" :value="year" />
        </el-select>
      </el-form-item>
      <el-form-item v-if="needsPeriod" label="期间">
        <el-select v-model="filters.months" multiple collapse-tags collapse-tags-tooltip class="month-select" placeholder="全部期间">
          <el-option label="全部" :value="0" />
          <el-option v-for="month in monthOptions" :key="month" :label="`${month}月`" :value="month" />
        </el-select>
      </el-form-item>
      <el-form-item label="资产分类">
        <el-select v-model="filters.categoryCode" clearable filterable class="filter-select">
          <el-option label="全部" value="" />
          <el-option v-for="item in categories" :key="item.categoryCode" :label="item.categoryName" :value="item.categoryCode" />
        </el-select>
      </el-form-item>
      <el-form-item label="使用部门">
        <el-select v-model="filters.departmentCode" clearable filterable class="filter-select">
          <el-option label="全部" value="" />
          <el-option v-for="item in departments" :key="item.valueCode" :label="item.valueName" :value="item.valueCode" />
        </el-select>
      </el-form-item>
      <el-form-item label="状态">
        <el-select v-model="filters.status" clearable class="filter-select">
          <el-option label="全部" value="" />
          <el-option label="在用" value="IN_USE" />
          <el-option label="闲置" value="IDLE" />
          <el-option label="维修" value="MAINTENANCE" />
          <el-option label="已处置" value="DISPOSED" />
        </el-select>
      </el-form-item>
      <el-form-item label="关键词">
        <el-input v-model="filters.keyword" class="keyword-input" placeholder="资产编码或名称" clearable />
      </el-form-item>
      <el-form-item>
        <el-button type="primary" :loading="loading" @click="loadReport">查询</el-button>
      </el-form-item>
    </el-form>

    <div class="summary-grid">
      <div class="summary-item">
        <span>报表</span>
        <strong>{{ report?.title || '-' }}</strong>
      </div>
      <div class="summary-item">
        <span>行数</span>
        <strong>{{ report?.totals?.['行数'] || '0' }}</strong>
      </div>
    </div>

    <el-table v-loading="loading" :data="reportRows" border class="report-table">
      <el-table-column
        v-for="column in reportColumns"
        :key="column"
        :prop="column"
        :label="column"
        min-width="140"
        show-overflow-tooltip
      />
      <template #empty>
        暂无资产报表数据
      </template>
    </el-table>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ArrowDown } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import {
  exportFixedAssetReport,
  getApiErrorMessage,
  getFixedAssetReport,
  listAssetCategories,
  listAuxiliaryValues,
  type AssetCategoryRecord,
  type AuxiliaryValue,
  type FixedAssetReportResult
} from '../api/p1'
import { downloadFile } from '../utils/download'

const reportTypes = [
  { label: '固定资产清单', value: 'asset-list' },
  { label: '折旧明细表', value: 'depreciation-detail' },
  { label: '资产变动表', value: 'asset-change' },
  { label: '逾龄资产表', value: 'over-age' },
  { label: '资产分类汇总', value: 'category-summary' },
  { label: '部门资产统计', value: 'department-statistics' }
]

const currentYear = new Date().getFullYear()
const filters = reactive({
  type: 'asset-list',
  year: currentYear,
  months: Array.from({ length: 12 }, (_, index) => index + 1),
  keyword: '',
  categoryCode: '',
  departmentCode: '',
  status: ''
})
const yearOptions = Array.from({ length: 4 }, (_, index) => currentYear - index)
const monthOptions = Array.from({ length: 12 }, (_, index) => index + 1)
const categories = ref<AssetCategoryRecord[]>([])
const departments = ref<AuxiliaryValue[]>([])
const report = ref<FixedAssetReportResult | null>(null)
const loading = ref(false)

const needsPeriod = computed(() => ['depreciation-detail', 'asset-change'].includes(filters.type))
const reportColumns = computed(() => report.value?.columns || [])
const reportRows = computed(() => (report.value?.rows || []).map((row) => row.values))

function tenantCode() {
  return window.localStorage.getItem('fms_tenant') || 'demo'
}

function queryPayload() {
  const selectedMonths = filters.months.includes(0) || filters.months.length === 0 ? monthOptions : filters.months
  return {
    tenantCode: tenantCode(),
    type: filters.type,
    year: needsPeriod.value ? filters.year : undefined,
    months: needsPeriod.value ? selectedMonths : undefined,
    keyword: filters.keyword,
    categoryCode: filters.categoryCode,
    departmentCode: filters.departmentCode,
    status: filters.status
  }
}

async function loadOptions() {
  try {
    const [categoryList, departmentList] = await Promise.all([
      listAssetCategories(tenantCode()),
      listAuxiliaryValues(tenantCode(), 'DEPARTMENT')
    ])
    categories.value = categoryList
    departments.value = departmentList.values.filter((item) => item.enabled)
  } catch (error) {
    ElMessage.warning(getApiErrorMessage(error, '资产报表筛选项加载失败'))
  }
}

async function loadReport() {
  loading.value = true
  try {
    report.value = await getFixedAssetReport(queryPayload())
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '资产报表加载失败'))
  } finally {
    loading.value = false
  }
}

async function runExport(format: 'csv' | 'xlsx') {
  try {
    const fileName = await downloadFile(await exportFixedAssetReport({ ...queryPayload(), format }))
    ElMessage.success(`报表已生成：${fileName}`)
  } catch (error) {
    if ((error as Error).name !== 'AbortError') {
      ElMessage.error(getApiErrorMessage(error, '资产报表导出失败'))
    }
  }
}

function printReport() {
  window.print()
}

onMounted(async () => {
  await loadOptions()
  await loadReport()
})
</script>

<style scoped>
.asset-report-page {
  width: 100%;
  min-width: 0;
  overflow: hidden;
}

.wide-select {
  width: 180px;
}

.year-select,
.month-select,
.filter-select {
  width: 132px;
}

.keyword-input {
  width: 220px;
}

.report-table {
  width: 100%;
}

@media print {
  .header-actions,
  .filter-bar,
  :deep(.el-menu),
  :deep(.top-bar) {
    display: none !important;
  }
}
</style>
