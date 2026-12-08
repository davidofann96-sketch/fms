<template>
  <section class="page-stack print-template-page">
    <div class="page-header">
      <div>
        <h2>打印模板</h2>
        <p>{{ tenantCode === 'system' ? '维护平台预置模板及查看其版本。' : '维护企业凭证打印模板、默认设置及版本。' }}</p>
      </div>
      <div class="header-actions button-row">
        <el-button @click="loadData">刷新</el-button>
        <el-button v-if="tenantCode === 'system' && templatePermissions.manageSystem" type="primary" :loading="initializingPresets" @click="initializePresets">初始化标准模板</el-button>
        <el-button v-if="canCreateTemplate" type="primary" @click="openCreate()">新增空白模板</el-button>
      </div>
    </div>

    <el-alert v-if="apiError" class="page-alert" type="error" show-icon :closable="false" :title="apiError" />

    <el-form class="filter-bar" :inline="true" :model="filters">
      <el-form-item label="凭证类型">
        <el-select v-model="filters.voucherType" clearable placeholder="全部" class="filter-select">
          <el-option v-for="item in voucherTypes" :key="item" :label="item" :value="item" />
        </el-select>
      </el-form-item>
      <el-form-item label="来源">
        <el-select v-model="filters.source" clearable placeholder="全部" class="filter-select">
          <el-option label="系统预置" value="系统预置" />
          <el-option label="企业自定义" value="企业自定义" />
        </el-select>
      </el-form-item>
      <el-form-item label="状态">
        <el-select v-model="filters.status" clearable placeholder="全部" class="filter-select">
          <el-option label="启用" value="启用" />
          <el-option label="停用" value="停用" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button @click="resetFilters">重置</el-button>
        <el-button type="primary" @click="loadData">查询</el-button>
      </el-form-item>
    </el-form>

    <div class="summary-grid four-columns">
      <div class="summary-item">
        <span>模板总数</span>
        <strong>{{ filteredRows.length }}</strong>
      </div>
      <div class="summary-item">
        <span>系统预置</span>
        <strong>{{ systemCount }}</strong>
      </div>
      <div class="summary-item">
        <span>企业模板</span>
        <strong>{{ enterpriseCount }}</strong>
      </div>
      <div class="summary-item">
        <span>默认模板</span>
        <strong>{{ defaultCount }}</strong>
      </div>
    </div>

    <el-table v-loading="loading" :data="filteredRows" border :row-key="templateRowKey" empty-text="暂无打印模板">
      <el-table-column prop="voucherType" label="凭证类型" width="120" />
      <el-table-column prop="templateCode" label="模板编号" min-width="180" />
      <el-table-column prop="templateName" label="模板名称" min-width="220" show-overflow-tooltip />
      <el-table-column label="来源" width="110">
        <template #default="{ row }">
          <el-tag :type="row.source === '系统预置' ? 'info' : 'success'">{{ row.source }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="默认" width="90">
        <template #default="{ row }">
          <el-tag v-if="row.defaultTemplate" :type="row.enabled ? 'success' : 'warning'">{{ row.enabled ? '是' : '默认已停用' }}</el-tag>
          <span v-else>-</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="当前版本" width="115">
        <template #default="{ row }">{{ row.currentVersionNo ?? '无已核版本' }}</template>
      </el-table-column>
      <el-table-column label="打印字段数" width="110" align="right">
        <template #default="{ row }">{{ row.components.length }}</template>
      </el-table-column>
      <el-table-column label="操作" width="430" fixed="right">
        <template #default="{ row }">
          <div class="row-actions">
            <el-button size="small" @click="openDetail(row)">详情</el-button>
            <el-tooltip v-if="canCreateTemplate && (row.source === '系统预置' || row.source === '企业自定义')"
              :disabled="hasCreateSource(row)" content="缺少可核实的来源版本。">
              <span><el-button size="small" :disabled="!hasCreateSource(row)" @click="openCreate(row)">
                {{ row.source === '系统预置' ? '从预置新建' : '克隆' }}
              </el-button></span>
            </el-tooltip>
            <el-button v-if="canEditTemplate(row)" size="small" @click="openEdit(row)">编辑</el-button>
            <el-button v-if="canEditTemplate(row) && row.templateId" size="small" @click="activeLayoutTemplateId = row.templateId">编辑布局</el-button>
            <template v-if="tenantCode !== 'system' && templatePermissions.manage && row.source === '企业自定义'">
              <el-button size="small" :disabled="row.defaultTemplate || !row.enabled" @click="setDefault(row)">设为默认</el-button>
              <el-button size="small" :loading="updatingStatus === row.templateCode" @click="toggleStatus(row)">
                {{ row.enabled ? '停用' : '启用' }}
              </el-button>
              <el-button size="small" type="danger" :disabled="row.defaultTemplate" @click="deleteTemplate(row)">删除</el-button>
            </template>
            <el-button v-if="tenantCode !== 'system' && templatePermissions.use" size="small" :disabled="!row.enabled" @click="openPreview(row)">预览</el-button>
          </div>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="detailVisible" title="打印模板详情" width="760px">
      <el-descriptions v-if="detailRow" :column="2" border>
        <el-descriptions-item label="模板编号">{{ detailRow.templateCode }}</el-descriptions-item>
        <el-descriptions-item label="模板名称">{{ detailRow.templateName }}</el-descriptions-item>
        <el-descriptions-item label="凭证类型">{{ detailRow.voucherType }}</el-descriptions-item>
        <el-descriptions-item label="来源">{{ detailRow.source }}</el-descriptions-item>
        <el-descriptions-item label="默认">{{ detailRow.defaultTemplate ? '是' : '否' }}</el-descriptions-item>
        <el-descriptions-item label="状态">{{ detailRow.enabled ? '启用' : '停用' }}</el-descriptions-item>
        <el-descriptions-item label="当前版本">{{ detailRow.currentVersionNo ?? '无已核版本' }}</el-descriptions-item>
        <el-descriptions-item label="来源模板" :span="2">{{ detailRow.sourceTemplateCode || '无' }}</el-descriptions-item>
      </el-descriptions>
      <section v-if="detailRow && canReadTemplateHistory(detailRow)" v-loading="loadingHistory">
        <h3>版本历史</h3>
        <el-alert v-if="historyError" type="error" show-icon :closable="false" :title="historyError" />
        <el-table v-else :data="historyRows" row-key="versionId" empty-text="暂无已记录版本">
          <el-table-column prop="versionNo" label="版本" width="90" />
          <el-table-column prop="schemaVersion" label="布局格式" min-width="120" />
          <el-table-column prop="createdAt" label="保存时间" min-width="195" />
          <el-table-column label="操作" width="105">
            <template #default="{ row }"><el-button link type="primary" @click="openVersion(row)">查看快照</el-button></template>
          </el-table-column>
        </el-table>
        <div v-if="!historyError && historyTotal > 20n" class="button-row">
          <el-button :disabled="historyPage <= 1 || loadingHistory" @click="loadHistory(historyPage - 1)">上一页</el-button>
          <span>第 {{ historyPage }} 页</span>
          <el-button :disabled="BigInt(historyPage) * 20n >= historyTotal || loadingHistory" @click="loadHistory(historyPage + 1)">下一页</el-button>
        </div>
        <template v-if="versionDetail">
          <h4>版本 {{ versionDetail.versionNo }} 快照</h4>
          <PrintHistoryImages v-if="versionDetail.layoutJson !== null" :key="versionDetail.versionId"
            :tenant-code="tenantCode" :template-id="versionDetail.templateId" :version-id="versionDetail.versionId"
            :layout-json="versionDetail.layoutJson" />
          <el-form label-position="top">
            <el-form-item label="打印字段"><el-input v-if="versionDetail.componentsJson !== null" type="textarea" :model-value="versionDetail.componentsJson" readonly /><span v-else>无已记录字段</span></el-form-item>
            <el-form-item label="布局"><el-input v-if="versionDetail.layoutJson !== null" type="textarea" :model-value="versionDetail.layoutJson" readonly /><span v-else>无已记录布局</span></el-form-item>
          </el-form>
        </template>
      </section>
      <el-table v-if="detailRow" class="dialog-table" :data="detailRow.components.map((name: string, index: number) => ({ index: index + 1, name }))" border size="small">
        <el-table-column prop="index" label="序号" width="80" />
        <el-table-column prop="name" label="打印字段" />
      </el-table>
      <template #footer>
        <el-button type="primary" @click="detailVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="createVisible" :title="createSource ? '从已有版本新建模板' : '新增空白模板'" width="520px">
      <el-form label-width="96px" :disabled="creatingTemplate" @submit.prevent="submitCreate">
        <el-form-item v-if="createSource" label="来源版本">
          {{ createSource.templateName || createSource.templateCode }} · {{ createSource.currentVersionNo }}
        </el-form-item>
        <el-form-item label="模板名称" required>
          <el-input v-model="createForm.templateName" />
        </el-form-item>
        <el-form-item label="凭证类型" required>
          <el-select v-model="createForm.voucherType" :disabled="Boolean(createSource)" placeholder="请选择凭证类型">
            <el-option v-for="item in voucherTypes" :key="item" :label="item" :value="item" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <p>新模板保存后为停用状态，不会替换当前默认模板。</p>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="creatingTemplate" @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="creatingTemplate" @click="submitCreate">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="editVisible" :title="`编辑模板：${editForm.templateCode}`" width="760px">
      <el-form label-width="96px">
        <el-form-item label="模板名称" required>
          <el-input v-model="editForm.templateName" placeholder="请输入模板名称" />
        </el-form-item>
        <el-form-item label="打印字段" required>
          <div class="component-editor">
            <div v-for="(field, index) in editForm.components" :key="index" class="component-row">
              <el-input v-model="editForm.components[index]" placeholder="请输入字段名称" />
              <el-button :disabled="editForm.components.length <= 1" @click="removeComponent(index)">删除</el-button>
            </div>
            <el-button @click="addComponent">新增字段</el-button>
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingEdit" @click="saveEdit">保存</el-button>
      </template>
    </el-dialog>

    <PrintLayoutEditor v-if="activeLayoutTemplateId" :key="activeLayoutTemplateId" :template-id="activeLayoutTemplateId"
      :tenant-code="tenantCode" @close="activeLayoutTemplateId = null" @saved="finishLayoutEdit" />

    <el-dialog v-model="previewVisible" title="打印预览" width="860px">
      <el-empty v-if="!previewData" description="请选择模板后预览" />
      <section v-else class="print-preview">
        <header>
          <h3>{{ previewData.templateName }}</h3>
          <span>{{ previewData.voucherType }}</span>
        </header>
        <el-alert type="info" show-icon :closable="false" title="当前为模板字段预览；凭证列表中的单张打印和批量打印会带入实际凭证数据。" />
        <div class="component-preview">
          <span v-for="field in previewData.components" :key="field">{{ field }}</span>
        </div>
        <article v-for="voucher in previewData.vouchers" :key="voucher.voucherId" class="voucher-preview-card">
          <div class="preview-meta">
            <span>企业：{{ voucher.companyName }}</span>
            <span>编号：{{ voucher.voucherNo }}</span>
            <span>日期：{{ voucher.voucherDate }}</span>
            <span>附单据数：{{ voucher.attachmentCount ?? '' }}</span>
          </div>
          <strong>{{ voucher.summary }}</strong>
          <el-table :data="voucher.entries" border size="small">
            <el-table-column prop="subjectName" label="科目" min-width="160" />
            <el-table-column prop="summary" label="摘要" min-width="160" />
            <el-table-column prop="debitAmount" label="借方金额" width="120" align="right" />
            <el-table-column prop="creditAmount" label="贷方金额" width="120" align="right" />
          </el-table>
        </article>
      </section>
      <template #footer>
        <el-button @click="previewVisible = false">关闭</el-button>
        <el-button type="primary" @click="windowPrint">打印</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  createPrintTemplate,
  deletePrintTemplate,
  disablePrintTemplate,
  enablePrintTemplate,
  getApiErrorMessage,
  getPrintTemplateDetail,
  getPrintTemplateVersion,
  initializeSystemPrintPresets,
  listPrintTemplates,
  listPrintTemplateVersions,
  previewPrintTemplate,
  setDefaultPrintTemplate,
  updatePrintTemplate,
  type PrintTemplatePreview,
  type PrintTemplateListRecord,
  type PrintTemplateVersion,
  type PrintTemplateVersionDetail
} from '../api/p1'
import { hasStoredPermission } from '../utils/stored-permission'
import { tenantQueryContext } from '../utils/tenant-query-context'
import PrintLayoutEditor from './print-layout-editor.vue'
import PrintHistoryImages from './print-history-images.vue'

const voucherTypes = ['记账凭证', '收款凭证', '付款凭证', '转账凭证']
const tenantCode = computed(() => window.localStorage.getItem('fms_tenant') || 'demo')
const loading = ref(false)
const apiError = ref('')
const rows = ref<PrintTemplateListRecord[]>([])
const detailVisible = ref(false)
const detailRow = ref<PrintTemplateListRecord | null>(null)
const historyRows = ref<PrintTemplateVersion[]>([])
const historyPage = ref(1)
const historyTotal = ref(0n)
const historyError = ref('')
const loadingHistory = ref(false)
const versionDetail = ref<PrintTemplateVersionDetail | null>(null)
let historyRequest = 0
let versionRequest = 0
const editVisible = ref(false)
const activeLayoutTemplateId = ref<string | null>(null)
const previewVisible = ref(false)
const previewData = ref<PrintTemplatePreview | null>(null)
const updatingStatus = ref('')
const savingEdit = ref(false)
const createVisible = ref(false)
const creatingTemplate = ref(false)
const initializingPresets = ref(false)
const createSource = ref<PrintTemplateListRecord | null>(null)
const createForm = reactive({ templateName: '', voucherType: '' })
const templatePermissions = computed(() => {
  void tenantQueryContext.generation
  return {
    manage: hasStoredPermission('print_template:view') && hasStoredPermission('print_template:manage'),
    manageSystem: hasStoredPermission('print_template:view') && hasStoredPermission('print_template:system:manage'),
    use: hasStoredPermission('print_template:use')
  }
})
const canCreateTemplate = computed(() => tenantCode.value !== 'system' && templatePermissions.value.manage)

const filters = reactive({
  voucherType: '',
  source: '',
  status: ''
})

const editForm = reactive({
  templateCode: '',
  templateName: '',
  expectedVersion: '',
  components: ['']
})

const filteredRows = computed(() => rows.value.filter((row) => {
  if (filters.voucherType && row.voucherType !== filters.voucherType) return false
  if (filters.source && row.source !== filters.source) return false
  if (filters.status && (row.enabled ? '启用' : '停用') !== filters.status) return false
  return true
}))
const systemCount = computed(() => filteredRows.value.filter((row) => row.source === '系统预置').length)
const enterpriseCount = computed(() => filteredRows.value.filter((row) => row.source === '企业自定义').length)
const defaultCount = computed(() => filteredRows.value.filter((row) => row.defaultTemplate).length)

function templateRowKey(row: PrintTemplateListRecord) {
  return `${row.source === '系统预置' ? 'system' : 'enterprise'}:${row.templateId ?? row.templateCode}`
}

function resetFilters() {
  filters.voucherType = ''
  filters.source = ''
  filters.status = ''
  loadData()
}

function canReadTemplateHistory(row: PrintTemplateListRecord) {
  return Boolean(row.templateId) && (tenantCode.value === 'system' ? row.source === '系统预置' : row.source === '企业自定义')
}

function isCurrentDetail(id: string, generation: number) {
  return detailVisible.value && detailRow.value?.templateId === id && generation === tenantQueryContext.generation
}

watch(detailVisible, visible => {
  if (!visible) {
    historyRequest++
    versionRequest++
    loadingHistory.value = false
  }
}, { flush: 'sync' })

async function openDetail(row: PrintTemplateListRecord) {
  historyRequest++
  versionRequest++
  historyRows.value = []
  historyPage.value = 1
  historyTotal.value = 0n
  historyError.value = ''
  versionDetail.value = null
  loadingHistory.value = false
  detailRow.value = row
  detailVisible.value = true
  if (!row.templateId || !canReadTemplateHistory(row)) return
  const id = row.templateId
  const request = historyRequest
  const generation = tenantQueryContext.generation
  loadingHistory.value = true
  try {
    const detail = await getPrintTemplateDetail(tenantCode.value, id)
    if (request !== historyRequest || !isCurrentDetail(id, generation)) return
    if (detail.templateId !== id) throw new Error('模板身份不一致')
    detailRow.value = detail
    await loadHistory(1)
  } catch (error) {
    if (request === historyRequest && isCurrentDetail(id, generation)) {
      historyError.value = getApiErrorMessage(error, '模板详情暂不可读取')
    }
  } finally {
    if (request === historyRequest) loadingHistory.value = false
  }
}

async function loadHistory(page: number) {
  const id = detailRow.value?.templateId
  if (!id || !detailRow.value || !canReadTemplateHistory(detailRow.value)) return
  const request = ++historyRequest
  const generation = tenantQueryContext.generation
  loadingHistory.value = true
  historyError.value = ''
  versionDetail.value = null
  versionRequest++
  try {
    const result = await listPrintTemplateVersions(tenantCode.value, id, page, 20)
    if (request !== historyRequest || !isCurrentDetail(id, generation)) return
    historyRows.value = result.records
    historyPage.value = result.page
    historyTotal.value = BigInt(result.total)
  } catch (error) {
    if (request === historyRequest && isCurrentDetail(id, generation)) {
      historyError.value = getApiErrorMessage(error, '模板版本历史暂不可读取')
    }
  } finally {
    if (request === historyRequest) loadingHistory.value = false
  }
}

async function openVersion(version: PrintTemplateVersion) {
  const id = detailRow.value?.templateId
  if (!id || version.templateId !== id) return
  const request = ++versionRequest
  const generation = tenantQueryContext.generation
  versionDetail.value = null
  try {
    const detail = await getPrintTemplateVersion(tenantCode.value, id, version.versionId)
    if (request !== versionRequest || !isCurrentDetail(id, generation)) return
    if (detail.templateId !== id || detail.versionId !== version.versionId) throw new Error('模板版本身份不一致')
    versionDetail.value = detail
  } catch (error) {
    if (request === versionRequest && isCurrentDetail(id, generation)) {
      ElMessage.error(getApiErrorMessage(error, '模板版本快照暂不可读取'))
    }
  }
}

function canEditTemplate(row: PrintTemplateListRecord) {
  return tenantCode.value === 'system'
    ? templatePermissions.value.manageSystem && row.source === '系统预置'
    : templatePermissions.value.manage && row.source === '企业自定义'
}

function openEdit(row: PrintTemplateListRecord) {
  if (!canEditTemplate(row)) return
  if (!/^[1-9][0-9]*$/.test(row.revision)) {
    ElMessage.warning('未取得模板当前修订，请先刷新。')
    return
  }
  editForm.templateCode = row.templateCode
  editForm.templateName = row.templateName ?? ''
  editForm.expectedVersion = row.revision
  editForm.components = [...row.components]
  editVisible.value = true
}

function finishLayoutEdit() {
  activeLayoutTemplateId.value = null
  void loadData()
}

function addComponent() {
  editForm.components.push('')
}

function removeComponent(index: number) {
  editForm.components.splice(index, 1)
}

async function loadData() {
  loading.value = true
  apiError.value = ''
  try {
    rows.value = await listPrintTemplates(tenantCode.value)
  } catch (error) {
    apiError.value = '打印模板加载失败，请检查后端服务和打印模板权限。'
    ElMessage.error(apiError.value)
  } finally {
    loading.value = false
  }
}

async function initializePresets() {
  if (initializingPresets.value || tenantQueryContext.changing || tenantCode.value !== 'system'
    || !templatePermissions.value.manageSystem) return
  const generation = tenantQueryContext.generation
  initializingPresets.value = true
  try {
    await initializeSystemPrintPresets()
    if (generation !== tenantQueryContext.generation) return
    ElMessage.success('标准模板已就绪')
    await loadData()
  } catch (error) {
    if (generation === tenantQueryContext.generation) {
      ElMessage.error(getApiErrorMessage(error, '标准模板初始化失败'))
    }
  } finally {
    initializingPresets.value = false
  }
}

function hasCreateSource(row: PrintTemplateListRecord) {
  return Boolean(row.templateId && row.currentVersionId && row.currentVersionNo)
}

function openCreate(row?: PrintTemplateListRecord) {
  if (!canCreateTemplate.value || (row && !hasCreateSource(row))) return
  createSource.value = row ?? null
  createForm.templateName = ''
  createForm.voucherType = row?.voucherType ?? ''
  createVisible.value = true
}

async function submitCreate() {
  if (!canCreateTemplate.value || creatingTemplate.value) return
  const { templateName, voucherType } = createForm
  if (!templateName.trim() || !voucherTypes.includes(voucherType)) {
    ElMessage.warning('请输入模板名称并选择凭证类型')
    return
  }
  const source = createSource.value
  const common = { templateName, voucherType }
  creatingTemplate.value = true
  try {
    if (source) {
      if (!source.templateId || !source.currentVersionId) return
      await createPrintTemplate(tenantCode.value, {
        ...common, createMode: source.source === '系统预置' ? 'COPY_SYSTEM' : 'CLONE_TENANT',
        sourceTemplateId: source.templateId, sourceVersionId: source.currentVersionId
      })
    } else {
      await createPrintTemplate(tenantCode.value, { ...common, createMode: 'BLANK' })
    }
    createVisible.value = false
    ElMessage.success('企业打印模板已创建')
    await loadData()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '创建打印模板失败'))
  } finally {
    creatingTemplate.value = false
  }
}

async function saveEdit() {
  const permitted = tenantCode.value === 'system' ? templatePermissions.value.manageSystem : templatePermissions.value.manage
  if (!permitted || savingEdit.value || !editForm.expectedVersion) return
  const components = [...editForm.components]
  if (!editForm.templateName.trim()) {
    ElMessage.warning('请输入模板名称')
    return
  }
  if (!components.length || components.some(item => !item.trim())) {
    ElMessage.warning('请填写打印字段名称')
    return
  }
  savingEdit.value = true
  try {
    await updatePrintTemplate(editForm.templateCode, tenantCode.value, {
      templateName: editForm.templateName,
      components,
      expectedVersion: editForm.expectedVersion
    })
    ElMessage.success('打印模板已保存')
    editVisible.value = false
    await loadData()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '保存打印模板失败'))
  } finally {
    savingEdit.value = false
  }
}

async function deleteTemplate(row: PrintTemplateListRecord) {
  try {
    await ElMessageBox.confirm(`确认删除“${row.templateName}”？`, '删除打印模板', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
    await deletePrintTemplate(row.templateCode, tenantCode.value)
    ElMessage.success('打印模板已删除')
    await loadData()
  } catch (error) {
    if (error !== 'cancel') {
      ElMessage.error('删除打印模板失败')
    }
  }
}

async function setDefault(row: PrintTemplateListRecord) {
  try {
    await setDefaultPrintTemplate(row.templateCode, tenantCode.value)
    ElMessage.success('已设为默认模板')
    await loadData()
  } catch (error) {
    ElMessage.error('设置默认模板失败')
  }
}

async function toggleStatus(row: PrintTemplateListRecord) {
  if (!templatePermissions.value.manage || row.source !== '企业自定义' || updatingStatus.value) return
  updatingStatus.value = row.templateCode
  try {
    if (row.enabled) {
      const consequence = row.defaultTemplate ? '停用后默认指向保留，打印时需选用其他已启用模板或重新设置默认。' : '停用后不可将该模板选入新的打印。'
      try {
        await ElMessageBox.confirm(`确认停用“${row.templateName || row.templateCode}”？${consequence}`, '停用打印模板', {
          type: 'warning', confirmButtonText: '确认停用', cancelButtonText: '取消'
        })
      } catch { return }
      if (!templatePermissions.value.manage) return
      await disablePrintTemplate(row.templateCode, tenantCode.value)
      ElMessage.success('模板已停用')
    } else {
      await enablePrintTemplate(row.templateCode, tenantCode.value)
      ElMessage.success('模板已启用')
    }
    await loadData()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '模板状态更新失败'))
  } finally {
    updatingStatus.value = ''
  }
}

async function openPreview(row: PrintTemplateListRecord) {
  if (!templatePermissions.value.use || !row.enabled) return
  try {
    previewData.value = await previewPrintTemplate({
      tenantCode: tenantCode.value,
      templateCode: row.templateCode,
      voucherIds: []
    })
    previewVisible.value = true
  } catch (error) {
    ElMessage.error('打印预览加载失败')
  }
}

function windowPrint() {
  window.print()
}

onMounted(loadData)
</script>

<style scoped>
.dialog-table {
  margin-top: 16px;
}

.component-editor {
  display: flex;
  flex-direction: column;
  gap: 8px;
  width: 100%;
}

.component-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: 8px;
}

.component-preview {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 12px 0;
}

.component-preview span {
  border: 1px solid #dcdfe6;
  border-radius: 4px;
  padding: 6px 10px;
  color: #606266;
  background: #f8fafc;
}

.print-preview header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 12px;
}

.voucher-preview-card {
  margin-top: 16px;
}

.preview-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  margin-bottom: 8px;
  color: #606266;
}
</style>
