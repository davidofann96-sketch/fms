<template>
  <section class="page-stack asset-inventory-page">
    <div class="page-header">
      <div>
        <h2>资产盘点</h2>
        <p>新建盘点、录入实盘状态、查看差异，并按凭证模板生成盘点差异草稿凭证。</p>
      </div>
      <div class="header-actions">
        <el-dropdown trigger="click" @command="downloadTemplate">
          <el-button>模板下载</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="xlsx">Excel 模板</el-dropdown-item>
              <el-dropdown-item command="csv">CSV 模板</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button @click="showImportTip">导入</el-button>
        <el-dropdown trigger="click" @command="exportInventories">
          <el-button>导出</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="xlsx">导出 Excel</el-dropdown-item>
              <el-dropdown-item command="csv">导出 CSV</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button @click="load">刷新</el-button>
        <el-button type="primary" @click="openCreate">新建盘点</el-button>
      </div>
    </div>

    <div class="summary-grid four-columns">
      <div class="summary-item"><span>盘点单</span><strong>{{ inventories.length }}</strong></div>
      <div class="summary-item"><span>盘点资产</span><strong>{{ selectedInventory?.items.length || 0 }}</strong></div>
      <div class="summary-item"><span>差异数量</span><strong>{{ differenceRows.length }}</strong></div>
      <div class="summary-item"><span>已生成凭证</span><strong>{{ voucherCount }}</strong></div>
    </div>

    <el-table v-loading="loading" :data="inventories" border empty-text="暂无资产盘点单" @row-click="selectInventory">
      <el-table-column prop="inventoryNo" label="盘点单号" min-width="160" />
      <el-table-column prop="inventoryName" label="盘点名称" min-width="180" />
      <el-table-column prop="inventoryDate" label="盘点日期" width="130" />
      <el-table-column label="状态" width="130">
        <template #default="{ row }"><el-tag>{{ statusName(row.status) }}</el-tag></template>
      </el-table-column>
      <el-table-column label="资产数量" width="110" align="right">
        <template #default="{ row }">{{ row.items.length }}</template>
      </el-table-column>
      <el-table-column label="差异数量" width="110" align="right">
        <template #default="{ row }">{{ row.items.filter(isDifference).length }}</template>
      </el-table-column>
      <el-table-column label="操作" width="280" fixed="right">
        <template #default="{ row }">
          <div class="row-actions">
            <el-button size="small" @click.stop="openDetail(row)">详情</el-button>
            <el-button size="small" type="primary" @click.stop="openItems(row)">录入结果</el-button>
            <el-button size="small" @click.stop="openDifference(row)">差异报告</el-button>
            <el-tooltip content="盘点单删除接口尚未开放，不能执行删除" :enterable="false">
              <span><el-button size="small" type="danger" disabled>删除</el-button></span>
            </el-tooltip>
          </div>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="detailVisible" title="盘点单详情" width="min(980px, 96vw)">
      <el-descriptions v-if="selectedInventory" border :column="3">
        <el-descriptions-item label="盘点单号">{{ selectedInventory.inventoryNo }}</el-descriptions-item>
        <el-descriptions-item label="盘点名称">{{ selectedInventory.inventoryName }}</el-descriptions-item>
        <el-descriptions-item label="盘点日期">{{ selectedInventory.inventoryDate }}</el-descriptions-item>
        <el-descriptions-item label="状态">{{ statusName(selectedInventory.status) }}</el-descriptions-item>
        <el-descriptions-item label="资产数量">{{ selectedInventory.items.length }}</el-descriptions-item>
        <el-descriptions-item label="差异数量">{{ differenceRows.length }}</el-descriptions-item>
      </el-descriptions>
      <el-table :data="selectedInventory?.items || []" border class="detail-table" empty-text="暂无盘点资产">
        <el-table-column prop="assetCode" label="资产编码" min-width="140" />
        <el-table-column prop="assetName" label="资产名称" min-width="160" show-overflow-tooltip />
        <el-table-column label="实盘状态" width="110">
          <template #default="{ row }">{{ actualStatusName(row.actualStatus) }}</template>
        </el-table-column>
        <el-table-column prop="bookLocation" label="账面地点" min-width="120" />
        <el-table-column prop="actualLocation" label="实盘地点" min-width="120" />
      </el-table>
      <template #footer>
        <el-button type="primary" @click="selectedInventory && openDifference(selectedInventory)">差异报告</el-button>
        <el-button @click="detailVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="differenceVisible" :title="`差异报告：${selectedInventory?.inventoryNo || ''}`" width="min(1180px, 96vw)">
      <el-table :data="differenceRows" border empty-text="暂无盘点差异">
        <el-table-column prop="assetCode" label="资产编码" min-width="140" />
        <el-table-column prop="assetName" label="资产名称" min-width="160" show-overflow-tooltip />
        <el-table-column label="实盘状态" width="110">
          <template #default="{ row }">{{ actualStatusName(row.actualStatus) }}</template>
        </el-table-column>
        <el-table-column prop="bookLocation" label="账面地点" min-width="120" />
        <el-table-column prop="actualLocation" label="实盘地点" min-width="120" />
        <el-table-column label="账面数量" width="100" align="right"><template #default="{ row }">{{ money(row.bookQuantity) }}</template></el-table-column>
        <el-table-column label="实盘数量" width="100" align="right"><template #default="{ row }">{{ money(row.actualQuantity) }}</template></el-table-column>
        <el-table-column label="盘盈金额" width="120" align="right"><template #default="{ row }">{{ surplusAmount(row) }}</template></el-table-column>
        <el-table-column label="盘亏金额" width="120" align="right"><template #default="{ row }">{{ lossAmount(row) }}</template></el-table-column>
        <el-table-column prop="differenceReason" label="差异原因" width="110" />
        <el-table-column prop="voucherInternalNo" label="草稿凭证" min-width="145" />
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <el-tooltip v-if="row.voucherId" content="已生成草稿凭证，不能重复生成" :enterable="false">
              <span><el-button size="small" disabled>生成凭证</el-button></span>
            </el-tooltip>
            <el-button v-else size="small" type="primary" :loading="postingItemId === row.itemId" @click="createVoucher(row)">生成凭证</el-button>
          </template>
        </el-table-column>
      </el-table>
      <template #footer>
        <el-button @click="differenceVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="createVisible" title="新建资产盘点" width="min(640px, 92vw)">
      <el-form :model="createForm" label-width="100px">
        <el-form-item label="盘点名称" required><el-input v-model.trim="createForm.inventoryName" placeholder="例如：2026年3月固定资产盘点" /></el-form-item>
        <el-form-item label="盘点日期" required><el-date-picker v-model="createForm.inventoryDate" value-format="YYYY-MM-DD" /></el-form-item>
        <el-form-item label="资产分类">
          <el-select v-model="createForm.scopeCategoryCode" clearable filterable placeholder="全部分类" class="form-control">
            <el-option label="全部分类" value="" />
            <el-option v-for="item in categories" :key="item.categoryCode" :label="item.categoryName" :value="item.categoryCode" />
          </el-select>
        </el-form-item>
        <el-form-item label="使用部门">
          <el-select v-model="createForm.scopeDepartmentCode" clearable filterable placeholder="全部部门" class="form-control">
            <el-option label="全部部门" value="" />
            <el-option v-for="item in departments" :key="item.valueCode" :label="item.valueName" :value="item.valueCode" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="createInventory">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="itemsVisible" title="录入盘点结果" width="min(1120px, 96vw)" destroy-on-close>
      <el-alert type="info" :closable="false" title="盘盈资产可新增一行；盘亏或毁损会在差异报告中生成调账凭证入口。" />
      <div class="dialog-actions">
        <el-button @click="addSurplusRow">新增盘盈资产</el-button>
      </div>
      <el-table :data="editableItems" border max-height="520" empty-text="暂无盘点资产">
        <el-table-column prop="assetCode" label="资产编码" width="140" />
        <el-table-column prop="assetName" label="资产名称" min-width="160" />
        <el-table-column prop="bookLocation" label="账面地点" min-width="120" />
        <el-table-column label="实盘状态" width="140">
          <template #default="{ row }">
            <el-select v-model="row.actualStatus">
              <el-option v-for="item in actualStatusOptions" :key="item.value" :label="item.label" :value="item.value" />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column label="实盘地点" min-width="140">
          <template #default="{ row }"><el-input v-model.trim="row.actualLocation" placeholder="请输入实盘地点" /></template>
        </el-table-column>
        <el-table-column label="实盘部门" min-width="140">
          <template #default="{ row }"><el-input v-model.trim="row.actualDepartmentCode" placeholder="请输入部门" /></template>
        </el-table-column>
        <el-table-column label="盘盈金额" width="130" align="right">
          <template #default="{ row }">
            <el-input v-model="row.surplusAmount" inputmode="decimal" :disabled="row.actualStatus !== 'SURPLUS'" @focus="selectInput" />
          </template>
        </el-table-column>
        <el-table-column label="备注" min-width="160">
          <template #default="{ row }"><el-input v-model.trim="row.remark" placeholder="请输入备注" /></template>
        </el-table-column>
      </el-table>
      <template #footer>
        <el-button @click="itemsVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingItems" @click="saveItems">保存</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  createAssetInventory,
  createAssetInventoryVoucher,
  getApiErrorMessage,
  listAssetCategories,
  listAssetInventories,
  listAuxiliaryValues,
  saveAssetInventoryItems,
  type AssetCategoryRecord,
  type AssetInventoryItem,
  type AssetInventoryItemPayload,
  type AssetInventoryResult,
  type AuxiliaryValue
} from '../api/p1'
import { downloadFile } from '../utils/download'

interface EditableInventoryItem extends AssetInventoryItem {
  surplusAmount?: string
}

const actualStatusOptions = [
  { label: '正常', value: 'NORMAL' },
  { label: '毁损', value: 'DAMAGED' },
  { label: '丢失', value: 'LOST' },
  { label: '盘盈', value: 'SURPLUS' }
] as const

const loading = ref(false)
const creating = ref(false)
const savingItems = ref(false)
const postingItemId = ref<number | null>(null)
const inventories = ref<AssetInventoryResult[]>([])
const selectedInventory = ref<AssetInventoryResult | null>(null)
const categories = ref<AssetCategoryRecord[]>([])
const departments = ref<AuxiliaryValue[]>([])
const createVisible = ref(false)
const itemsVisible = ref(false)
const detailVisible = ref(false)
const differenceVisible = ref(false)
const editableItems = ref<EditableInventoryItem[]>([])
const createForm = reactive({
  inventoryName: '',
  inventoryDate: new Date().toISOString().slice(0, 10),
  scopeCategoryCode: '',
  scopeDepartmentCode: ''
})

const differenceRows = computed(() => selectedInventory.value?.items.filter(isDifference) || [])
const voucherCount = computed(() => differenceRows.value.filter((item) => item.voucherId).length)

function tenantCode() { return window.localStorage.getItem('fms_tenant') || '' }
function money(value: number) { return Number(value || 0).toFixed(2) }
function isDifference(item: AssetInventoryItem) { return item.actualStatus !== 'NORMAL' || Number(item.differenceQuantity || 0) !== 0 }
function selectInput(event: FocusEvent) { (event.target as HTMLInputElement | null)?.select() }
function surplusAmount(item: AssetInventoryItem) { return item.actualStatus === 'SURPLUS' ? money(item.differenceAmount) : '0.00' }
function lossAmount(item: AssetInventoryItem) { return ['LOST', 'DAMAGED'].includes(item.actualStatus) ? money(Math.abs(item.differenceAmount || item.bookAmount || 0)) : '0.00' }

function statusName(status: string) {
  return status === 'DRAFT' ? '草稿' : status === 'DIFFERENCE_REPORTED' ? '已生成差异' : status
}

function actualStatusName(status: string) {
  return actualStatusOptions.find((item) => item.value === status)?.label || status
}

async function load() {
  loading.value = true
  try {
    inventories.value = await listAssetInventories(tenantCode())
    if (selectedInventory.value) {
      selectedInventory.value = inventories.value.find((item) => item.inventoryId === selectedInventory.value?.inventoryId) || null
    }
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '资产盘点加载失败'))
  } finally {
    loading.value = false
  }
}

function selectInventory(row: AssetInventoryResult) {
  selectedInventory.value = row
}

function openDetail(row: AssetInventoryResult) {
  selectedInventory.value = row
  detailVisible.value = true
}

function openDifference(row: AssetInventoryResult) {
  selectedInventory.value = row
  differenceVisible.value = true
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
    ElMessage.warning(getApiErrorMessage(error, '盘点筛选项加载失败'))
  }
}

function openCreate() {
  createForm.inventoryName = `${new Date().getFullYear()}年固定资产盘点`
  createForm.inventoryDate = new Date().toISOString().slice(0, 10)
  createForm.scopeCategoryCode = ''
  createForm.scopeDepartmentCode = ''
  createVisible.value = true
}

async function createInventory() {
  if (!createForm.inventoryName || !createForm.inventoryDate) {
    ElMessage.warning('请填写盘点名称和盘点日期')
    return
  }
  creating.value = true
  try {
    const result = await createAssetInventory({
      tenantCode: tenantCode(),
      inventoryName: createForm.inventoryName,
      inventoryDate: createForm.inventoryDate,
      scopeCategoryCode: createForm.scopeCategoryCode,
      scopeDepartmentCode: createForm.scopeDepartmentCode
    })
    createVisible.value = false
    selectedInventory.value = result
    await load()
    ElMessage.success('盘点单已创建')
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '新建盘点失败'))
  } finally {
    creating.value = false
  }
}

function openItems(row: AssetInventoryResult) {
  selectedInventory.value = row
  editableItems.value = row.items.map((item) => ({ ...item, surplusAmount: item.actualStatus === 'SURPLUS' ? String(item.differenceAmount || '') : '' }))
  itemsVisible.value = true
}

function addSurplusRow() {
  editableItems.value.push({
    itemId: -Date.now(),
    inventoryId: selectedInventory.value?.inventoryId || 0,
    tenantCode: tenantCode(),
    assetId: 0,
    assetCode: '盘盈资产',
    assetName: '盘盈资产',
    categoryCode: '',
    bookDepartmentCode: '',
    bookLocation: '',
    actualStatus: 'SURPLUS',
    actualDepartmentCode: '',
    actualLocation: '',
    remark: '盘盈资产',
    bookQuantity: 0,
    actualQuantity: 1,
    differenceQuantity: 1,
    bookAmount: 0,
    differenceAmount: 0,
    differenceReason: '盘盈',
    voucherId: 0,
    voucherInternalNo: '',
    surplusAmount: ''
  })
}

async function saveItems() {
  if (!selectedInventory.value) return
  const payload: AssetInventoryItemPayload[] = editableItems.value.map((item) => ({
    assetId: item.assetId,
    actualStatus: item.actualStatus,
    actualDepartmentCode: item.actualDepartmentCode,
    actualLocation: item.actualLocation,
    remark: item.remark,
    surplusAmount: Number(item.surplusAmount || 0)
  }))
  savingItems.value = true
  try {
    const result = await saveAssetInventoryItems(selectedInventory.value.inventoryId, tenantCode(), payload)
    selectedInventory.value = result
    itemsVisible.value = false
    await load()
    ElMessage.success('盘点结果已保存')
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '保存盘点结果失败'))
  } finally {
    savingItems.value = false
  }
}

async function createVoucher(row: AssetInventoryItem) {
  if (!selectedInventory.value) return
  postingItemId.value = row.itemId
  try {
    const result = await createAssetInventoryVoucher(selectedInventory.value.inventoryId, row.itemId, tenantCode())
    ElMessage.success(`草稿凭证已生成：${result.voucherInternalNo || result.voucherId}`)
    await load()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '生成草稿凭证失败'))
  } finally {
    postingItemId.value = null
  }
}

async function downloadTemplate(format: 'csv' | 'xlsx') {
  const content = [
    '盘点名称,盘点日期,资产分类,使用部门',
    '2026年固定资产盘点,2026-07-11,机器设备,财务部'
  ].join('\n')
  const fileName = await downloadFile({
    fileName: `资产盘点导入模板.${format === 'xlsx' ? 'xls' : 'csv'}`,
    contentType: format === 'xlsx' ? 'application/vnd.ms-excel;charset=utf-8' : 'text/csv;charset=utf-8',
    content: `\uFEFF${content}`
  })
  ElMessage.success(`模板已保存：${fileName}`)
}

function showImportTip() {
  ElMessage.info('资产盘点批量导入将在盘点单导入工单中开放；当前请先新建盘点单后录入结果')
}

async function exportInventories(format: 'csv' | 'xlsx') {
  const rows = [
    '盘点单号,盘点名称,盘点日期,状态,资产数量,差异数量,已生成凭证',
    ...inventories.value.map((row) => [
      row.inventoryNo,
      row.inventoryName,
      row.inventoryDate,
      statusName(row.status),
      row.items.length,
      row.items.filter(isDifference).length,
      row.items.filter((item) => item.voucherId).length
    ].join(','))
  ].join('\n')
  const fileName = await downloadFile({
    fileName: `资产盘点列表.${format === 'xlsx' ? 'xls' : 'csv'}`,
    contentType: format === 'xlsx' ? 'application/vnd.ms-excel;charset=utf-8' : 'text/csv;charset=utf-8',
    content: `\uFEFF${rows}`
  })
  ElMessage.success(`导出文件已保存：${fileName}`)
}

onMounted(async () => {
  await Promise.all([loadOptions(), load()])
})
</script>

<style scoped>
.asset-inventory-page {
  width: 100%;
  min-width: 0;
  overflow: hidden;
}

.dialog-actions {
  margin: 12px 0;
}

.detail-table {
  margin-top: 16px;
}
</style>
