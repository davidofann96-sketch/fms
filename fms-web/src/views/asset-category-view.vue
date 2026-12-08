<template>
  <section class="page-stack asset-category-page">
    <div class="page-header">
      <div>
        <h2>资产分类</h2>
        <p>维护资产分类、默认折旧参数和会计科目映射。</p>
      </div>
      <div class="header-actions">
        <el-button v-if="rows.length === 0" :loading="initializing" @click="initialize">初始化预置分类</el-button>
        <el-button type="primary" @click="openCreate">新增分类</el-button>
      </div>
    </div>

    <el-form class="filter-bar" inline>
      <el-form-item label="关键词">
        <el-input v-model.trim="filters.keyword" clearable placeholder="分类编码或名称" />
      </el-form-item>
      <el-form-item label="状态">
        <el-select v-model="filters.status" clearable placeholder="全部" class="filter-select">
          <el-option label="启用" value="enabled" />
          <el-option label="停用" value="disabled" />
        </el-select>
      </el-form-item>
      <el-button @click="resetFilters">重置</el-button>
      <el-button type="primary" @click="load">查询</el-button>
    </el-form>

    <div v-if="canManageBatch" class="row-actions category-batch-actions">
      <el-button :disabled="!canStartBatch" @click="previewBatchStatus(true)">批量启用</el-button>
      <el-button :disabled="!canStartBatch" @click="previewBatchStatus(false)">批量停用</el-button>
      <span aria-live="polite">{{ selectedBatchRows.length ? `已选 ${selectedBatchRows.length} 项` : '请先选择需要操作的数据' }}</span>
      <el-button v-if="selectedBatchRows.length" link :disabled="Boolean(batchBusy)" @click="clearBatchSelection">取消选择</el-button>
    </div>
    <el-alert v-if="canManageBatch && pendingBatch" type="warning" :closable="false" show-icon
      :title="batchMessage || '批量启停结果待确认，请查询原结果或重试原请求。'">
      <el-button link type="primary" :loading="batchBusy === 'query'" :disabled="Boolean(batchBusy)"
        @click="resolveBatchStatus('query')">查询原结果</el-button>
      <el-button link type="primary" :loading="batchBusy === 'retry'" :disabled="Boolean(batchBusy)"
        @click="resolveBatchStatus('retry')">重试原请求</el-button>
    </el-alert>

    <el-table
      ref="categoryTable"
      v-loading="loading"
      :data="treeRows"
      row-key="categoryCode"
      :tree-props="{ children: 'children', checkStrictly: true }"
      border
      default-expand-all
      empty-text="暂无资产分类"
      @selection-change="selectBatchCategories"
    >
      <el-table-column v-if="canManageBatch" type="selection" width="48" :selectable="canSelectBatchCategory" />
      <el-table-column prop="categoryCode" label="分类编码" min-width="150" />
      <el-table-column prop="categoryName" label="分类名称" min-width="150" />
      <el-table-column label="层级" width="80"><template #default="{ row }">{{ row.level === 1 ? '一级' : '二级' }}</template></el-table-column>
      <el-table-column prop="defaultUsefulYears" label="默认年限" width="100" />
      <el-table-column label="残值率" width="90"><template #default="{ row }">{{ row.residualRate }}%</template></el-table-column>
      <el-table-column prop="defaultMethod" label="折旧方法" min-width="130" />
      <el-table-column label="科目映射" min-width="240">
        <template #default="{ row }">{{ row.assetSubjectCode }} / {{ row.accumulatedDepreciationSubjectCode }}<span v-if="row.impairmentSubjectCode"> / {{ row.impairmentSubjectCode }}</span></template>
      </el-table-column>
      <el-table-column label="状态" width="90"><template #default="{ row }"><el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</el-tag></template></el-table-column>
      <el-table-column label="操作" width="310" fixed="right">
        <template #default="{ row }">
          <div class="row-actions">
            <el-button size="small" @click="showDetail(row)">详情</el-button>
            <el-button size="small" @click="openEdit(row)">编辑</el-button>
            <el-button size="small" :disabled="categoryActionPending" @click="runCategoryAction(row, 'status')">{{ row.enabled ? '停用' : '启用' }}</el-button>
            <el-button size="small" type="danger" :disabled="categoryActionPending" @click="runCategoryAction(row, 'delete')">删除</el-button>
          </div>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog :model-value="Boolean(batchPreview)" :title="batchPreview?.enabled ? '批量启用确认' : '批量停用确认'"
      width="min(960px, 95vw)" @update:model-value="closeBatchPreview">
      <template v-if="batchPreview">
        <p v-if="!batchPreview.command" role="status">本批无法提交，请查看各项结果。</p>
        <p v-else-if="batchPreview.enabled">启用后，分类可按现有资格供后续业务选用。</p>
        <p v-else>停用后，该分类不可用于新增卡片或改选。下级分类和现有卡片继续按各自规则处理，符合条件时可再次启用。</p>
        <el-table :data="batchPreview.items" row-key="categoryCode" max-height="384" border>
          <el-table-column prop="categoryCode" label="分类编码" min-width="110" />
          <el-table-column label="分类名称" min-width="130"><template #default="{ row }">{{ row.impact?.categoryName || '—' }}</template></el-table-column>
          <el-table-column label="分类 ID" min-width="135"><template #default="{ row }">{{ row.categoryId || '—' }}</template></el-table-column>
          <el-table-column label="当前状态" width="94"><template #default="{ row }">{{ batchCategoryState(row.currentEnabled) }}</template></el-table-column>
          <el-table-column label="目标状态" width="94"><template #default="{ row }">{{ batchCategoryState(row.targetEnabled) }}</template></el-table-column>
          <el-table-column label="影响及限制" min-width="240">
            <template #default="{ row }">
              <div v-if="row.impact">{{ impactSummary(row.impact) }}</div>
              <div v-if="row.reason">{{ row.reason }}</div>
            </template>
          </el-table-column>
        </el-table>
      </template>
      <template #footer>
        <el-button @click="closeBatchPreview(false)">{{ batchPreview?.command ? '取消' : '关闭' }}</el-button>
        <el-button v-if="batchPreview?.command" type="primary" @click="submitBatchStatus">确认{{ batchPreview.enabled ? '启用' : '停用' }}</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="detailVisible" title="资产分类详情" width="720px">
      <el-descriptions v-if="detailRow" :column="2" border>
        <el-descriptions-item label="分类编码">{{ detailRow.categoryCode }}</el-descriptions-item>
        <el-descriptions-item label="分类名称">{{ detailRow.categoryName }}</el-descriptions-item>
        <el-descriptions-item label="上级分类">{{ detailRow.parentCode || '无' }}</el-descriptions-item>
        <el-descriptions-item label="状态">{{ detailRow.enabled ? '启用' : '停用' }}</el-descriptions-item>
        <el-descriptions-item label="默认折旧方法">{{ detailRow.defaultMethod }}</el-descriptions-item>
        <el-descriptions-item label="默认折旧年限">{{ detailRow.defaultUsefulYears }} 年</el-descriptions-item>
        <el-descriptions-item label="默认残值率">{{ detailRow.residualRate }}%</el-descriptions-item>
        <el-descriptions-item label="固定资产科目">{{ detailRow.assetSubjectCode }}</el-descriptions-item>
        <el-descriptions-item label="累计折旧科目">{{ detailRow.accumulatedDepreciationSubjectCode }}</el-descriptions-item>
        <el-descriptions-item label="减值准备科目">{{ detailRow.impairmentSubjectCode || '未设置' }}</el-descriptions-item>
        <el-descriptions-item label="规则继承" :span="2">资产卡片选择本分类后继承默认方法、年限和残值率；卡片可按权限覆盖，且不反向修改分类。</el-descriptions-item>
      </el-descriptions>
      <template #footer><el-button @click="detailVisible = false">关闭</el-button></template>
    </el-dialog>

    <el-dialog v-model="editorVisible" :title="editingCode ? '编辑资产分类' : '新增资产分类'" width="760px">
      <el-form :model="form" label-width="130px">
        <div class="form-grid two-columns">
          <el-form-item label="上级分类">
            <el-select v-model="form.parentCode" clearable placeholder="不选择则为一级分类">
              <el-option v-for="item in parentOptions" :key="item.categoryCode" :label="`${item.categoryCode} ${item.categoryName}`" :value="item.categoryCode" />
            </el-select>
          </el-form-item>
          <el-form-item label="分类编码" required>
            <el-input v-model.trim="form.categoryCode" placeholder="请输入企业内唯一编码" />
          </el-form-item>
          <el-form-item label="分类名称" required><el-input v-model.trim="form.categoryName" /></el-form-item>
          <el-form-item label="默认折旧年限" required><el-input-number v-model="form.defaultUsefulYears" :min="1" controls-position="right" /></el-form-item>
          <el-form-item label="默认残值率" required><el-input-number v-model="form.residualRate" :min="0" :max="100" :precision="2" controls-position="right" /></el-form-item>
          <el-form-item label="默认折旧方法" required>
            <el-select v-model="form.defaultMethod"><el-option v-for="method in methods" :key="method" :label="method" :value="method" /></el-select>
          </el-form-item>
          <el-form-item label="固定资产科目" required><subject-select v-model="form.assetSubjectCode" :subjects="assetSubjects" /></el-form-item>
          <el-form-item label="累计折旧科目" required><subject-select v-model="form.accumulatedDepreciationSubjectCode" :subjects="assetSubjects" /></el-form-item>
          <el-form-item label="减值准备科目"><subject-select v-model="form.impairmentSubjectCode" :subjects="assetSubjects" clearable /></el-form-item>
          <el-form-item label="启用状态"><el-switch v-model="form.enabled" active-text="启用" inactive-text="停用" /></el-form-item>
        </div>
      </el-form>
      <template #footer>
        <el-button @click="editorVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submit">保存</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, defineComponent, h, onBeforeUnmount, onMounted, reactive, ref, shallowRef, watch } from 'vue'
import { isAxiosError } from 'axios'
import { ElMessage, ElMessageBox, ElOption, ElSelect, type TableInstance } from 'element-plus'
import {
  createAssetCategory,
  deleteAssetCategory,
  getAssetCategory,
  getAssetCategoryBatchStatusResult,
  getAssetCategoryImpact,
  getApiErrorMessage,
  initializeAssetCategories,
  listAccountingSubjects,
  listAssetCategories,
  precheckAssetCategoryBatchStatus,
  updateAssetCategory,
  updateAssetCategoryBatchStatus,
  updateAssetCategoryStatus,
  type AccountingSubject,
  type AssetCategoryBatchPrecheck,
  type AssetCategoryBatchStatusInput,
  type AssetCategoryImpact,
  type AssetCategoryPayload,
  type AssetCategoryRecord
} from '../api/p1'
import { CROSS_SESSION_STORAGE_KEY } from '../utils/cross-tenant-session'
import { hasStoredPermission } from '../utils/stored-permission'
import { tenantQueryContext } from '../utils/tenant-query-context'

const SubjectSelect = defineComponent({
  props: { modelValue: { type: String, required: true }, subjects: { type: Array as () => AccountingSubject[], required: true }, clearable: Boolean },
  emits: ['update:modelValue'],
  setup(props, { emit }) {
    return () => h(ElSelect, {
      modelValue: props.modelValue, filterable: true, clearable: props.clearable,
      placeholder: '搜索末级启用资产类科目', 'onUpdate:modelValue': (value: string) => emit('update:modelValue', value)
    }, () => props.subjects.map(subject => h(ElOption, {
      key: subject.subjectCode, label: `${subject.subjectCode} ${subject.subjectName}`, value: subject.subjectCode
    })))
  }
})

type TreeCategory = AssetCategoryRecord & { children?: TreeCategory[] }
type BatchPreview = {
  enabled: boolean
  items: AssetCategoryBatchPrecheck['items']
  command: Omit<AssetCategoryBatchStatusInput, 'operationId'> | null
  current: () => boolean
}

const tenantCode = () => window.localStorage.getItem('fms_tenant') || ''
const year = new Date().getFullYear()
const methods = ['平均年限法', '工作量法', '双倍余额递减法', '年数总和法']
const rows = ref<AssetCategoryRecord[]>([])
const subjects = ref<AccountingSubject[]>([])
const loading = ref(false)
const saving = ref(false)
const categoryActionPending = ref(false)
const initializing = ref(false)
const editorVisible = ref(false)
const detailVisible = ref(false)
const detailRow = ref<AssetCategoryRecord | null>(null)
const editingCode = ref('')
const categoryTable = ref<TableInstance>()
const selectedBatchRows = ref<AssetCategoryRecord[]>([])
const batchPreview = shallowRef<BatchPreview | null>(null)
const batchBusy = ref<'preview' | 'submit' | 'query' | 'retry' | null>(null)
const batchMessage = ref('')
let batchRequest = 0
let batchStorageScope = batchStorageKey()
const pendingBatch = shallowRef(readPendingBatch(batchStorageScope))
const canManageBatch = computed(() => captureCategoryAction().current() && batchStorageKey() !== null)
const canStartBatch = computed(() => canManageBatch.value && selectedBatchRows.value.length > 0
  && !loading.value && !pendingBatch.value && !batchBusy.value && !batchPreview.value)
const filters = reactive({ keyword: '', status: '' })
const form = reactive({
  parentCode: '', categoryCode: '', categoryName: '', defaultUsefulYears: 10, residualRate: 5,
  defaultMethod: '平均年限法', assetSubjectCode: '', accumulatedDepreciationSubjectCode: '',
  impairmentSubjectCode: '', enabled: true
})

const assetSubjects = computed(() => subjects.value.filter(item => item.category === '资产' && item.leaf && item.enabled))
const parentOptions = computed(() => rows.value.filter(item => item.level === 1 && item.categoryCode !== editingCode.value))
const filteredRows = computed(() => rows.value.filter(item => {
  if (filters.status === 'enabled' && !item.enabled) return false
  if (filters.status === 'disabled' && item.enabled) return false
  return !filters.keyword || `${item.categoryCode}${item.categoryName}`.includes(filters.keyword)
}))
const treeRows = computed<TreeCategory[]>(() => {
  const byCode = new Map<string, TreeCategory>()
  filteredRows.value.forEach(item => byCode.set(item.categoryCode, { ...item, children: [] }))
  const roots: TreeCategory[] = []
  byCode.forEach(item => {
    const parent = item.parentCode ? byCode.get(item.parentCode) : undefined
    if (parent) parent.children?.push(item)
    else roots.push(item)
  })
  return roots
})

async function showDetail(row: AssetCategoryRecord) {
  try {
    detailRow.value = await getAssetCategory(row.categoryCode, tenantCode())
    detailVisible.value = true
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '资产分类详情加载失败'))
  }
}
async function load() {
  loading.value = true
  try { rows.value = await listAssetCategories(tenantCode()) }
  catch (error) { ElMessage.error(getApiErrorMessage(error, '资产分类加载失败')) }
  finally { loading.value = false }
}
async function loadSubjects() {
  try { subjects.value = (await listAccountingSubjects(tenantCode(), year)).subjects }
  catch (error) { ElMessage.error(getApiErrorMessage(error, '会计科目加载失败')) }
}
async function initialize() {
  initializing.value = true
  try { rows.value = await initializeAssetCategories(tenantCode(), year); ElMessage.success('预置资产分类已生成') }
  catch (error) { ElMessage.error(getApiErrorMessage(error, '资产分类初始化失败')) }
  finally { initializing.value = false }
}
function openCreate() {
  editingCode.value = ''
  editingCategory = null
  editorContext = captureCategoryAction()
  Object.assign(form, { parentCode: '', categoryCode: '', categoryName: '', defaultUsefulYears: 10, residualRate: 5, defaultMethod: '平均年限法', assetSubjectCode: '', accumulatedDepreciationSubjectCode: '', impairmentSubjectCode: '', enabled: true })
  editorVisible.value = true
}
function openEdit(row: AssetCategoryRecord) {
  editingCode.value = row.categoryCode
  editingCategory = { ...row }
  editorContext = captureCategoryAction()
  Object.assign(form, row)
  editorVisible.value = true
}
function payload(): AssetCategoryPayload {
  return { tenantCode: tenantCode(), year, categoryCode: form.categoryCode, parentCode: form.parentCode, categoryName: form.categoryName, defaultUsefulYears: form.defaultUsefulYears, residualRate: form.residualRate, defaultMethod: form.defaultMethod, assetSubjectCode: form.assetSubjectCode, accumulatedDepreciationSubjectCode: form.accumulatedDepreciationSubjectCode, impairmentSubjectCode: form.impairmentSubjectCode, enabled: form.enabled }
}
async function submit() {
  if (saving.value) return
  const context = editorContext
  if (!context?.current()) return
  const current = () => editorContext === context && editorVisible.value && context.current()
  if (!form.categoryCode || !form.categoryName || !form.assetSubjectCode || !form.accumulatedDepreciationSubjectCode) { ElMessage.warning('请完整填写必填项'); return }
  const code = editingCode.value
  const original = editingCategory
  const draft = payload()
  saving.value = true
  try {
    let expectedImpact: string | undefined
    if (code && original && categoryEditNeedsImpact(original, draft)) {
      const impact = await getAssetCategoryImpact(code, context.tenant)
      if (!current() || impact.categoryCode !== code) return
      if (impact.updatedAt !== original.updatedAt || impact.enabled !== original.enabled) {
        ElMessage.warning('分类资料已变化，请重新打开编辑')
        return
      }
      await ElMessageBox.confirm(
        `保存分类“${impact.categoryName}”的变更？${impactSummary(impact)} 新默认值只用于以后采用默认值的业务。已有卡片参数、冻结记录和下级启停状态保持原值。`,
        '确认修改影响', { type: 'warning' })
      if (!current()) return
      expectedImpact = impact.expectedImpact
    }
    if (code) await updateAssetCategory(code, draft, expectedImpact)
    else await createAssetCategory(draft)
    if (!current()) return
    editorVisible.value = false
    ElMessage.success('资产分类已保存')
    await load()
  } catch (error) {
    if (current() && error !== 'cancel' && error !== 'close') ElMessage.error(getApiErrorMessage(error, '资产分类保存失败'))
  }
  finally { saving.value = false }
}
let editorContext: ReturnType<typeof captureCategoryAction> | null = null
let editingCategory: AssetCategoryRecord | null = null

function categoryEditNeedsImpact(original: AssetCategoryRecord, draft: AssetCategoryPayload) {
  return original.categoryCode !== draft.categoryCode
    || (original.parentCode ?? '') !== (draft.parentCode ?? '')
    || original.defaultMethod !== draft.defaultMethod
    || original.defaultUsefulYears !== draft.defaultUsefulYears
    || original.residualRate !== draft.residualRate
    || original.assetSubjectCode !== draft.assetSubjectCode
    || original.accumulatedDepreciationSubjectCode !== draft.accumulatedDepreciationSubjectCode
    || (original.impairmentSubjectCode ?? '') !== (draft.impairmentSubjectCode ?? '')
    || original.enabled !== draft.enabled
}

function captureCategoryAction() {
  const tenant = tenantCode()
  const generation = tenantQueryContext.generation
  const login = window.localStorage.getItem('fms_login_instance')
  const current = () => !!login && login === window.localStorage.getItem('fms_login_instance')
    && !tenantQueryContext.changing && generation === tenantQueryContext.generation && tenant === tenantCode()
    && hasStoredPermission('asset_category:manage')
  return { tenant, current }
}

function impactSummary(impact: AssetCategoryImpact) {
  const enabledChildren = impact.children.filter(child => child.enabled).length
  return `下级分类 ${impact.children.length} 项（启用 ${enabledChildren} 项），资产卡片 ${impact.cards} 张，盘点范围 ${impact.inventoryScopes} 项，盘点明细 ${impact.inventoryItems} 行。`
}

function batchStorageKey() {
  const storage = window.localStorage
  const login = storage.getItem('fms_login_instance')
  const tenant = tenantCode()
  if (tenantQueryContext.changing || !login || !tenant || storage.getItem(CROSS_SESSION_STORAGE_KEY) !== null) return null
  return JSON.stringify(['asset-category-batch-status', login, storage.getItem('fms_auth_source'), tenant])
}

function validBatchCategoryId(value: unknown): value is string {
  return typeof value === 'string' && /^[1-9]\d{0,18}$/.test(value) && BigInt(value) <= 9223372036854775807n
}

function validBatchImpact(value: unknown): value is string {
  return typeof value === 'string' && /^[0-9a-f]{64}$/.test(value)
}

function readPendingBatch(key: string | null): AssetCategoryBatchStatusInput | null {
  if (!key) return null
  try {
    const value = JSON.parse(window.sessionStorage.getItem(key) ?? 'null') as AssetCategoryBatchStatusInput | null
    if (value && value.tenantCode === tenantCode() && typeof value.enabled === 'boolean'
      && typeof value.operationId === 'string' && /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(value.operationId)
      && validBatchImpact(value.expectedImpact) && Array.isArray(value.categoryIds) && value.categoryIds.length > 0
      && value.categoryIds.every(validBatchCategoryId) && new Set(value.categoryIds).size === value.categoryIds.length) return value
  } catch {
    return null
  }
  return null
}

function savePendingBatch(key: string, command: AssetCategoryBatchStatusInput | null) {
  pendingBatch.value = command
  try {
    if (command) window.sessionStorage.setItem(key, JSON.stringify(command))
    else window.sessionStorage.removeItem(key)
  } catch {
    if (command) ElMessage.warning('当前标签页无法保存原请求，请保持页面打开以便回查。')
  }
}

function canSelectBatchCategory(row: AssetCategoryRecord) {
  return canManageBatch.value && row.tenantCode === tenantCode() && !pendingBatch.value && !batchBusy.value
}

function selectBatchCategories(selection: AssetCategoryRecord[]) {
  selectedBatchRows.value = selection.filter(row => row.tenantCode === tenantCode())
  batchPreview.value = null
}

function clearBatchSelection() {
  categoryTable.value?.clearSelection()
  selectBatchCategories([])
}

function closeBatchPreview(visible: boolean) {
  if (!visible) batchPreview.value = null
}

function batchCategoryState(enabled: boolean | null) {
  return enabled === null ? '—' : enabled ? '启用' : '停用'
}

async function previewBatchStatus(enabled: boolean) {
  const key = batchStorageKey()
  const context = captureCategoryAction()
  if (!key || !context.current() || key !== batchStorageScope || !canStartBatch.value
    || selectedBatchRows.value.some(row => !canSelectBatchCategory(row))) return
  const categoryCodes = selectedBatchRows.value.map(row => row.categoryCode)
  if (new Set(categoryCodes).size !== categoryCodes.length) return

  const request = ++batchRequest
  const snapshot = filteredRows.value
  const current = () => request === batchRequest && context.current() && batchStorageKey() === key
    && snapshot === filteredRows.value && categoryCodes.length === selectedBatchRows.value.length
    && categoryCodes.every((code, index) => code === selectedBatchRows.value[index].categoryCode)
  batchBusy.value = 'preview'
  try {
    const precheck = await precheckAssetCategoryBatchStatus({ tenantCode: context.tenant, enabled, categoryCodes })
    if (!current()) return
    if (!Array.isArray(precheck?.items) || precheck.items.length !== categoryCodes.length
      || !precheck.items.every((item, index) => item?.categoryCode === categoryCodes[index] && item.targetEnabled === enabled)) {
      ElMessage.warning('预检结果与所选分类不一致，请重新预检。')
      return
    }
    const categoryIds = precheck.items.map(item => item.categoryId).filter(validBatchCategoryId)
    const expectedImpact = precheck.expectedImpact
    const command = precheck.canSubmit === true && validBatchImpact(expectedImpact)
      && new Set(categoryIds).size === precheck.items.length
      && precheck.items.every(item => !item.reason && typeof item.currentEnabled === 'boolean'
        && item.impact && item.impact.categoryCode === item.categoryCode && item.impact.enabled === item.currentEnabled)
      ? { tenantCode: context.tenant, enabled, categoryIds, expectedImpact } : null
    batchPreview.value = { enabled, items: precheck.items, current, command }
  } catch (error) {
    if (current()) ElMessage.error(getApiErrorMessage(error, '批量启停预检失败'))
  } finally {
    if (request === batchRequest) batchBusy.value = null
  }
}

async function submitBatchStatus() {
  const key = batchStorageKey()
  const preview = batchPreview.value
  if (!key || key !== batchStorageScope || !preview?.command || !preview.current() || pendingBatch.value || batchBusy.value) return
  if (!window.crypto?.getRandomValues) {
    ElMessage.error('当前浏览器无法安全生成批量请求编号。')
    return
  }
  const bytes = window.crypto.getRandomValues(new Uint8Array(16))
  bytes[6] = (bytes[6] & 0x0f) | 0x40
  bytes[8] = (bytes[8] & 0x3f) | 0x80
  const hex = Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('')
  const operationId = [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join('-')
  savePendingBatch(key, { ...preview.command, operationId })
  batchPreview.value = null
  await resolveBatchStatus('submit')
}

async function resolveBatchStatus(mode: 'submit' | 'query' | 'retry') {
  const key = batchStorageKey()
  const context = captureCategoryAction()
  const command = pendingBatch.value
  if (!key || key !== batchStorageScope || !command || command.tenantCode !== context.tenant || !context.current() || batchBusy.value) return
  const request = ++batchRequest
  const current = () => request === batchRequest && context.current() && batchStorageKey() === key && pendingBatch.value === command
  batchBusy.value = mode
  batchMessage.value = ''
  try {
    const outcome = mode === 'query' ? await getAssetCategoryBatchStatusResult(command.tenantCode, command.operationId)
      : await updateAssetCategoryBatchStatus(command)
    if (!current()) return
    const items = outcome?.status === 'COMMITTED' || outcome?.status === 'NO_CHANGE' ? outcome.result?.items : null
    if (outcome?.operationId !== command.operationId || !Array.isArray(items) || items.length !== command.categoryIds.length
      || !items.every((item, index) => item?.categoryId === command.categoryIds[index]
        && item.enabled === command.enabled && typeof item.changed === 'boolean')
      || items.some(item => item.changed) !== (outcome.status === 'COMMITTED')) return

    savePendingBatch(key, null)
    clearBatchSelection()
    const label = command.enabled ? '启用' : '停用'
    const changed = items.filter(item => item.changed).length
    ElMessage.success(`批量${label}完成，${changed} 项状态变更，${items.length - changed} 项状态未变。`)
    await load()
  } catch (error) {
    if (!current()) return
    const response = isAxiosError(error) ? error.response : undefined
    const message = getApiErrorMessage(error, '批量启停操作失败')
    const stale = response?.status === 409 && Number(response.data?.code) === 4509
    if (mode === 'submit' && (stale || response?.status === 400 || response?.status === 403 || response?.status === 422)) {
      savePendingBatch(key, null)
      ElMessage.error(stale ? `${message}。请重新预检。` : message)
    } else {
      batchMessage.value = getApiErrorMessage(error, '批量启停结果待确认，请查询原结果或重试原请求。')
    }
  } finally {
    if (request === batchRequest) batchBusy.value = null
  }
}

async function runCategoryAction(row: AssetCategoryRecord, action: 'status' | 'delete') {
  if (categoryActionPending.value) return
  const { tenant, current } = captureCategoryAction()
  if (!current()) return
  categoryActionPending.value = true
  try {
    const impact = await getAssetCategoryImpact(row.categoryCode, tenant)
    if (!current() || impact.categoryCode !== row.categoryCode) return
    if (action === 'status' && impact.enabled !== row.enabled) {
      ElMessage.warning('分类状态已变化，请刷新后重新选择')
      await load()
      return
    }
    const references = impactSummary(impact)
    if (action === 'delete' && !impact.canDelete) {
      await ElMessageBox.alert(`${references} 可在资产分类、资产卡片和资产盘点中查看对应记录。`, '分类存在引用，无法删除', { type: 'warning' })
      return
    }
    const label = action === 'delete' ? '删除' : impact.enabled ? '停用' : '启用'
    const detail = action === 'status' ? ' 下级分类和现有卡片状态保持原值。' : ''
    await ElMessageBox.confirm(`确认${label}资产分类“${impact.categoryName}”？${references}${detail}`,
      `${label}确认`, { type: 'warning' })
    if (!current()) return
    if (action === 'delete') await deleteAssetCategory(row.categoryCode, tenant, impact.expectedImpact)
    else await updateAssetCategoryStatus(row.categoryCode, tenant, !impact.enabled, impact.expectedImpact)
    if (!current()) return
    ElMessage.success(`资产分类已${label}`)
    await load()
  } catch (error) {
    if (current() && error !== 'cancel' && error !== 'close') {
      ElMessage.error(getApiErrorMessage(error, '资产分类操作失败'))
    }
  } finally {
    categoryActionPending.value = false
  }
}
function resetFilters() { Object.assign(filters, { keyword: '', status: '' }) }
watch(filteredRows, clearBatchSelection, { flush: 'sync' })
watch(() => tenantQueryContext.generation, () => {
  batchRequest++
  batchBusy.value = null
  batchMessage.value = ''
  clearBatchSelection()
  const key = batchStorageKey()
  if (key !== batchStorageScope) {
    batchStorageScope = key
    pendingBatch.value = readPendingBatch(key)
  }
}, { flush: 'sync' })
onBeforeUnmount(() => { batchRequest++ })
onMounted(async () => { await Promise.all([load(), loadSubjects()]) })
</script>

<style scoped>
.asset-category-page { width: 100%; min-width: 0; overflow: hidden; }
.category-batch-actions { flex-wrap: wrap; }
.filter-select { width: 150px; }
.two-columns { display: grid; grid-template-columns: 1fr 1fr; gap: 0 18px; }
@media (max-width: 800px) { .two-columns { grid-template-columns: 1fr; } }
</style>
