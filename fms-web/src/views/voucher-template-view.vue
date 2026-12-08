<template>
  <section class="page-stack voucher-template-page">
    <div class="page-header">
      <div>
        <h2>凭证模板</h2>
        <p v-if="templatePane === 'formal'">采用平台模板，配置统一制证使用的凭证类型、摘要与版式。</p>
        <p v-else>按适用业务配置科目和辅助核算映射，生成凭证时保留当时的模板记录。</p>
      </div>
      <el-button v-if="templatePane === 'legacy' && canManage" type="primary" @click="openCreate">新增模板</el-button>
    </div>

    <div>
      <el-radio-group v-model="templatePane" aria-label="凭证模板用途">
        <el-radio-button value="legacy">手工与旧业务模板</el-radio-button>
        <el-radio-button value="formal">正式业务凭证模板</el-radio-button>
      </el-radio-group>
    </div>

    <div v-if="formalOpened" v-show="templatePane === 'formal'">
      <FormalVoucherTemplatePanel
        :active="templatePane === 'formal'"
        :business-options="businessOptions"
        :shortcut-module="shortcutModule"
        :shortcut-type="shortcutType"
      />
    </div>

    <div v-show="templatePane === 'legacy'" class="page-stack">
    <el-form class="filter-bar" inline>
      <el-form-item label="模板类型">
        <el-select v-model="filters.templateType" clearable placeholder="全部" class="filter-select">
          <el-option label="手工模板" value="MANUAL" />
          <el-option label="业务模板" value="BUSINESS" />
        </el-select>
      </el-form-item>
      <el-form-item label="适用模块">
        <el-select v-model="filters.businessModule" clearable placeholder="全部" class="filter-select" @change="filters.businessType = ''">
          <el-option v-for="module in businessModules" :key="module" :label="module" :value="module" />
        </el-select>
      </el-form-item>
      <el-form-item v-if="filters.businessModule" label="适用业务">
        <el-select v-model="filters.businessType" clearable placeholder="全部" class="filter-select">
          <el-option v-for="type in filterBusinessTypes" :key="type" :label="type" :value="type" />
        </el-select>
      </el-form-item>
      <el-form-item label="状态">
        <el-select v-model="filters.status" clearable placeholder="全部" class="filter-select">
          <el-option label="使用中" value="active" />
          <el-option label="已归档" value="archived" />
        </el-select>
      </el-form-item>
      <el-form-item label="关键词">
        <el-input v-model.trim="filters.keyword" clearable placeholder="模板名称或适用业务" />
      </el-form-item>
      <el-button @click="resetFilters">重置</el-button>
      <el-button type="primary" @click="load">查询</el-button>
    </el-form>

    <el-table ref="templateTable" v-loading="loading" :data="filteredRows" border empty-text="暂无凭证模板">
      <el-table-column prop="templateName" label="模板名称" min-width="180" />
      <el-table-column label="模板类型" width="110">
        <template #default="{ row }">{{ row.templateType === 'MANUAL' ? '手工模板' : '业务模板' }}</template>
      </el-table-column>
      <el-table-column label="适用业务" min-width="180">
        <template #default="{ row }">{{ row.businessModule }} / {{ row.businessType }}</template>
      </el-table-column>
      <el-table-column label="匹配条件" min-width="190">
        <template #default="{ row }">{{ mappingText(row.matchCondition, '无附加条件') }}</template>
      </el-table-column>
      <el-table-column label="默认" width="80">
        <template #default="{ row }"><el-tag v-if="row.defaultTemplate" type="success">是</el-tag><span v-else>否</span></template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }"><el-tag :type="row.archived ? 'info' : 'success'">{{ row.archived ? '已归档' : '使用中' }}</el-tag></template>
      </el-table-column>
      <el-table-column label="操作" width="390" fixed="right">
        <template #default="{ row }">
          <div class="row-actions">
            <el-button size="small" @click="openDetail(row)">详情</el-button>
            <el-tooltip v-if="canManage" :content="row.archived ? '已归档模板不能编辑' : '编辑模板'">
              <span><el-button size="small" :disabled="row.archived" @click="openEdit(row)">编辑</el-button></span>
            </el-tooltip>
            <el-button size="small" @click="openChanges(row)">变更记录</el-button>
            <el-button size="small" @click="openSnapshots(row)">生成记录</el-button>
            <el-tooltip v-if="canManage" :content="row.archived ? '模板已归档' : '归档后不再用于生成新凭证'">
              <span><el-button size="small" :disabled="row.archived" @click="archive(row)">归档</el-button></span>
            </el-tooltip>
          </div>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="editorVisible" :title="editingId ? '编辑凭证模板' : '新增凭证模板'" width="920px">
      <el-form :model="form" label-width="100px">
        <div class="form-grid two-columns">
          <el-form-item label="模板名称" required>
            <el-input v-model.trim="form.templateName" maxlength="128" placeholder="请输入模板名称" />
          </el-form-item>
          <el-form-item label="模板类型" required>
            <el-radio-group v-model="form.templateType" @change="onTemplateTypeChange">
              <el-radio-button value="MANUAL">手工模板</el-radio-button>
              <el-radio-button value="BUSINESS">业务模板</el-radio-button>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="适用模块" required>
            <el-select v-model="form.businessModule" :disabled="form.templateType === 'MANUAL'" @change="onModuleChange">
              <el-option v-for="module in availableModules" :key="module" :label="module" :value="module" />
            </el-select>
          </el-form-item>
          <el-form-item label="适用业务" required>
            <el-select v-model="form.businessType" :disabled="form.templateType === 'MANUAL'" @change="resetSubjectRoles">
              <el-option v-for="item in businessTypesForModule" :key="item" :label="item" :value="item" />
            </el-select>
          </el-form-item>
          <el-form-item label="默认模板">
            <el-switch v-model="form.defaultTemplate" active-text="是" inactive-text="否" />
          </el-form-item>
          <el-form-item label="保存后生成草稿">
            <el-switch v-model="form.autoGenerateOnSave" :disabled="form.templateType !== 'BUSINESS'" active-text="是" inactive-text="否" />
          </el-form-item>
        </div>

        <h3 class="form-section-title">科目映射</h3>
        <el-alert
          class="section-help"
          type="info"
          :closable="false"
          title="每条科目映射由“凭证用途、借贷方向、末级科目”组成。生成凭证时，系统按业务金额来源匹配凭证用途，并按借方或贷方生成分录。"
        />
        <div class="mapping-header subject-mapping-row">
          <span>凭证用途</span>
          <span>借贷方向</span>
          <span>末级科目</span>
          <span>操作</span>
        </div>
        <div v-for="(item, index) in form.subjectMappings" :key="`subject-${index}`" class="mapping-row subject-mapping-row">
          <el-select v-model="item.role" filterable placeholder="选择凭证用途">
            <el-option v-for="role in subjectRoles" :key="role.value" :label="role.label" :value="role.value" />
          </el-select>
          <el-select v-model="item.direction" placeholder="借贷方向">
            <el-option label="借方" value="DEBIT" />
            <el-option label="贷方" value="CREDIT" />
          </el-select>
          <el-select v-model="item.subjectCode" filterable placeholder="搜索末级科目编码或名称">
            <el-option v-for="subject in leafSubjects" :key="subject.subjectCode" :label="`${subject.subjectCode} ${subject.subjectName}`" :value="subject.subjectCode" />
          </el-select>
          <el-button :disabled="form.subjectMappings.length === 1" @click="removeSubjectMapping(index)">删除</el-button>
        </div>
        <el-button class="section-add-button" @click="addSubjectMapping">新增科目映射</el-button>

        <h3 class="form-section-title">辅助核算映射</h3>
        <div v-if="form.dimensionMappings.length === 0" class="empty-inline">未配置辅助核算映射</div>
        <div v-for="(item, index) in form.dimensionMappings" :key="`dimension-${index}`" class="mapping-row">
          <el-select v-model="item.source" placeholder="选择业务字段">
            <el-option v-for="dimension in enabledDimensions" :key="dimension.dimCode" :label="dimension.displayName" :value="dimension.dimCode" />
          </el-select>
          <el-select v-model="item.target" placeholder="选择辅助核算维度">
            <el-option v-for="dimension in enabledDimensions" :key="dimension.dimCode" :label="dimension.displayName" :value="dimension.dimCode" />
          </el-select>
          <el-button @click="form.dimensionMappings.splice(index, 1)">删除</el-button>
        </div>
        <el-button class="section-add-button" @click="form.dimensionMappings.push({ source: '', target: '' })">新增维度映射</el-button>

        <h3 class="form-section-title">匹配条件</h3>
        <div v-if="form.matchConditions.length === 0" class="empty-inline">无附加条件，按默认模板匹配</div>
        <div v-for="(item, index) in form.matchConditions" :key="`condition-${index}`" class="mapping-row">
          <el-select v-model="item.field" placeholder="选择条件字段">
            <el-option v-for="field in conditionFields" :key="field" :label="field" :value="field" />
          </el-select>
          <el-input v-model.trim="item.value" placeholder="请输入精确匹配值" />
          <el-button @click="form.matchConditions.splice(index, 1)">删除</el-button>
        </div>
        <el-button class="section-add-button" @click="form.matchConditions.push({ field: '', value: '' })">新增匹配条件</el-button>
      </el-form>
      <template #footer>
        <el-button @click="editorVisible = false">取消</el-button>
        <el-button v-if="canManage" type="primary" :loading="saving" @click="submit">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="detailVisible" title="凭证模板详情" width="760px">
      <el-descriptions v-if="detailRow" :column="2" border>
        <el-descriptions-item label="模板名称">{{ detailRow.templateName }}</el-descriptions-item>
        <el-descriptions-item label="模板类型">{{ detailRow.templateType === 'MANUAL' ? '手工模板' : '业务模板' }}</el-descriptions-item>
        <el-descriptions-item label="适用业务">{{ detailRow.businessModule }} / {{ detailRow.businessType }}</el-descriptions-item>
        <el-descriptions-item label="状态">{{ detailRow.archived ? '已归档' : '使用中' }}</el-descriptions-item>
        <el-descriptions-item label="保存后生成草稿">{{ detailRow.autoGenerateOnSave ? '是' : '否' }}</el-descriptions-item>
        <el-descriptions-item label="科目映射" :span="2">{{ subjectMappingText(detailRow) }}</el-descriptions-item>
        <el-descriptions-item label="辅助核算映射" :span="2">{{ mappingText(detailRow.dimensionMapping, '未配置') }}</el-descriptions-item>
        <el-descriptions-item label="匹配条件" :span="2">{{ mappingText(detailRow.matchCondition, '无附加条件') }}</el-descriptions-item>
      </el-descriptions>
      <template #footer><el-button type="primary" @click="detailVisible = false">关闭</el-button></template>
    </el-dialog>

    <el-dialog v-model="changesVisible" title="模板变更记录" width="min(1080px, 94vw)">
      <el-table v-loading="changesLoading" :data="changeRows" border empty-text="暂无变更记录">
        <el-table-column prop="operationType" label="操作" width="100" />
        <el-table-column label="模板名称" min-width="180"><template #default="{ row }">{{ row.afterTemplate?.templateName || row.beforeTemplate?.templateName }}</template></el-table-column>
        <el-table-column label="适用业务" min-width="190"><template #default="{ row }">{{ row.afterTemplate?.businessModule }} / {{ row.afterTemplate?.businessType }}</template></el-table-column>
        <el-table-column label="企业版本" min-width="115">
          <template #default="{ row }">{{ row.templateVersionNo ? `第 ${row.templateVersionNo} 版` : '未知' }}</template>
        </el-table-column>
        <el-table-column label="采用来源" min-width="230">
          <template #default="{ row }">
            <template v-if="row.sourcePreset">
              <div>{{ row.sourcePreset.recordType === 'VOUCHER_MAPPING_PRESET' ? '平台业务模板' : '平台预置模板' }}</div>
              <div>模板 {{ row.sourcePreset.templateId }} · 第 {{ row.sourcePreset.versionNo }} 版</div>
            </template>
            <template v-else>-</template>
          </template>
        </el-table-column>
        <el-table-column label="操作时间" width="180"><template #default="{ row }">{{ formatTime(row.createdAt) }}</template></el-table-column>
      </el-table>
      <template #footer><el-button type="primary" @click="changesVisible = false">关闭</el-button></template>
    </el-dialog>

    <el-dialog v-model="snapshotsVisible" title="凭证生成记录" width="900px">
      <el-table v-loading="snapshotsLoading" :data="snapshotRows" border empty-text="暂无生成记录">
        <el-table-column prop="voucherId" label="凭证编号" width="120" />
        <el-table-column prop="businessType" label="业务类型" width="140" />
        <el-table-column prop="businessId" label="业务单号" width="120" />
        <el-table-column label="生成时模板版本" min-width="145">
          <template #default="{ row }">{{ row.templateVersion ? `第 ${row.templateVersion.versionNo} 版` : (row.templateId ? '未知' : '-') }}</template>
        </el-table-column>
        <el-table-column label="科目映射" min-width="240"><template #default="{ row }">{{ subjectMappingText(row) }}</template></el-table-column>
        <el-table-column label="辅助核算映射" min-width="190"><template #default="{ row }">{{ mappingText(row.dimensionMapping, '未配置') }}</template></el-table-column>
        <el-table-column label="生成时间" width="180"><template #default="{ row }">{{ formatTime(row.createdAt) }}</template></el-table-column>
      </el-table>
      <template #footer><el-button type="primary" @click="snapshotsVisible = false">关闭</el-button></template>
    </el-dialog>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useRoute } from 'vue-router'
import FormalVoucherTemplatePanel from './formal-voucher-template-panel.vue'
import {
  archiveUnifiedVoucherTemplate,
  createUnifiedVoucherTemplate,
  getApiErrorMessage,
  listAccountingSubjects,
  listAuxiliaryTypes,
  listAuxiliaryValues,
  listUnifiedVoucherTemplateChanges,
  listUnifiedVoucherTemplateSnapshots,
  listUnifiedVoucherTemplates,
  updateUnifiedVoucherTemplate,
  type AccountingSubject,
  type AuxiliaryGroup,
  type AuxiliaryType,
  type AuxiliaryValue,
  type UnifiedVoucherTemplate,
  type UnifiedVoucherTemplatePayload,
  type VoucherGenerationSnapshotRecord,
  type VoucherTemplateChangeRecord
} from '../api/p1'
import { hasStoredPermission } from '../utils/stored-permission'
import { tenantQueryContext } from '../utils/tenant-query-context'

type MappingRow = { role: string; direction: 'DEBIT' | 'CREDIT' | ''; subjectCode: string }
type DimensionRow = { source: string; target: string }
type ConditionRow = { field: string; value: string }
type RoleOption = { label: string; value: string }

const businessOptions: Record<string, string[]> = {
  固定资产: ['资产入账', '折旧计提', '资产处置', '盘点差异'],
  资金管理: ['收款', '付款', '内部转账', '银行对账'],
  凭证: ['手工凭证']
}
const roleOptions: Record<string, string[]> = {
  手工凭证: ['借方科目', '贷方科目'],
  资产入账: ['固定资产', '对方科目'],
  折旧计提: ['折旧费用', '累计折旧'],
  资产处置: ['固定资产科目', '累计折旧科目', '固定资产清理科目', '处置损益科目', '收款科目', '付款科目'],
  盘点差异: ['资产科目', '盘盈盘亏'],
  收款: ['资金科目', '对方科目'],
  付款: ['资金科目', '对方科目'],
  内部转账: ['转出科目', '转入科目'],
  银行对账: ['资金科目', '差异科目']
}

const tenantCode = () => window.localStorage.getItem('fms_tenant') || ''
const canManage = computed(() => !tenantQueryContext.changing && hasStoredPermission('voucher_template:manage'))
const route = useRoute()
const templatePane = ref<'legacy' | 'formal'>('legacy')
const formalOpened = ref(false)
const shortcutModule = computed(() => {
  const module = route.query.module
  return typeof module === 'string' && Object.hasOwn(businessOptions, module) ? module : ''
})
const shortcutType = computed(() => {
  const type = route.query.type
  return typeof type === 'string' && businessOptions[shortcutModule.value]?.includes(type) ? type : ''
})
const currentYear = new Date().getFullYear()
const rows = ref<UnifiedVoucherTemplate[]>([])
const templateTable = ref<{ setScrollLeft: (value: number) => void } | null>(null)
const subjects = ref<AccountingSubject[]>([])
const dimensions = ref<AuxiliaryType[]>([])
const departmentGroups = ref<AuxiliaryGroup[]>([])
const departmentValues = ref<AuxiliaryValue[]>([])
const loading = ref(false)
const saving = ref(false)
const editorVisible = ref(false)
const detailVisible = ref(false)
const changesVisible = ref(false)
const changesLoading = ref(false)
const snapshotsVisible = ref(false)
const snapshotsLoading = ref(false)
const editingId = ref<number | null>(null)
const detailRow = ref<UnifiedVoucherTemplate | null>(null)
const changeRows = ref<VoucherTemplateChangeRecord[]>([])
let changeRequestId = 0
const snapshotRows = ref<VoucherGenerationSnapshotRecord[]>([])
const filters = reactive({ templateType: '', businessModule: '', businessType: '', status: '', keyword: '' })
const form = reactive({
  templateName: '',
  templateType: 'BUSINESS' as 'MANUAL' | 'BUSINESS',
  businessModule: '固定资产',
  businessType: '资产入账',
  defaultTemplate: false,
  autoGenerateOnSave: false,
  subjectMappings: [{ role: '', direction: '', subjectCode: '' }] as MappingRow[],
  dimensionMappings: [] as DimensionRow[],
  matchConditions: [] as ConditionRow[]
})

const businessModules = computed(() => [...new Set([...Object.keys(businessOptions), ...rows.value.map((row) => row.businessModule)])])
const filterBusinessTypes = computed(() => [...new Set([
  ...(Object.hasOwn(businessOptions, filters.businessModule) ? businessOptions[filters.businessModule] : []),
  ...rows.value.filter((row) => row.businessModule === filters.businessModule).map((row) => row.businessType)
])])
const availableModules = computed(() => form.templateType === 'MANUAL' ? ['凭证'] : ['固定资产', '资金管理'])
const businessTypesForModule = computed(() => businessOptions[form.businessModule] || [])
const subjectRoles = computed<RoleOption[]>(() => {
  const base = (roleOptions[form.businessType] || []).map((role) => ({ label: role, value: role }))
  if (form.businessModule !== '固定资产' || form.businessType !== '折旧计提') return base
  const departmentRoles = departmentValues.value
    .filter((item) => item.enabled)
    .map((item) => ({ label: `折旧费用 / 部门：${item.valueName}`, value: `折旧费用:部门:${item.valueCode}` }))
  const groupRoles = departmentGroups.value
    .map((item) => ({ label: `折旧费用 / 组织层级：${item.groupName}`, value: `折旧费用:组织层级:${item.id}` }))
  return [...base, ...departmentRoles, ...groupRoles]
})
const leafSubjects = computed(() => subjects.value.filter((item) => item.leaf && item.enabled))
const enabledDimensions = computed(() => dimensions.value.filter((item) => item.enabled))
const conditionFields = computed(() => form.businessModule === '固定资产'
  ? ['资产分类', '部门', '项目', '自定义维度']
  : form.businessModule === '资金管理'
    ? ['资金账户', '结算方式', '客户', '供应商', '部门', '项目']
    : ['凭证字'])
const filteredRows = computed(() => rows.value.filter((row) => {
  if (filters.templateType && row.templateType !== filters.templateType) return false
  if (filters.businessModule && row.businessModule !== filters.businessModule) return false
  if (filters.businessType && row.businessType !== filters.businessType) return false
  if (filters.status === 'active' && row.archived) return false
  if (filters.status === 'archived' && !row.archived) return false
  return !filters.keyword || `${row.templateName}${row.businessModule}${row.businessType}`.includes(filters.keyword)
}))

async function load() {
  loading.value = true
  try {
    rows.value = await listUnifiedVoucherTemplates(tenantCode())
    await nextTick()
    templateTable.value?.setScrollLeft(0)
  }
  catch (error) { ElMessage.error(getApiErrorMessage(error, '凭证模板加载失败')) }
  finally { loading.value = false }
}

async function loadReferences() {
  try {
    const [subjectTree, dimensionRows, departmentList] = await Promise.all([
      listAccountingSubjects(tenantCode(), currentYear),
      listAuxiliaryTypes(tenantCode()),
      listAuxiliaryValues(tenantCode(), 'DEPARTMENT')
    ])
    subjects.value = subjectTree.subjects
    dimensions.value = dimensionRows
    departmentGroups.value = departmentList.groups
    departmentValues.value = departmentList.values
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '科目或辅助核算加载失败'))
  }
}

function openCreate() {
  if (!canManage.value) return
  editingId.value = null
  Object.assign(form, {
    templateName: '', templateType: 'BUSINESS', businessModule: '固定资产', businessType: '资产入账', defaultTemplate: false, autoGenerateOnSave: false,
    subjectMappings: [{ role: '', direction: '', subjectCode: '' }], dimensionMappings: [], matchConditions: []
  })
  editorVisible.value = true
}

function openEdit(row: UnifiedVoucherTemplate) {
  if (!canManage.value || row.archived) return
  editingId.value = row.templateId
  Object.assign(form, {
    templateName: row.templateName,
    templateType: row.templateType,
    businessModule: row.businessModule,
    businessType: row.businessType,
    defaultTemplate: row.defaultTemplate,
    autoGenerateOnSave: row.autoGenerateOnSave,
    subjectMappings: Object.entries(row.subjectMapping).map(([role, subjectCode]) => ({
      role,
      direction: row.subjectDirectionMapping?.[role] || defaultDirectionForRole(role),
      subjectCode
    })),
    dimensionMappings: Object.entries(row.dimensionMapping).map(([source, target]) => ({ source, target })),
    matchConditions: Object.entries(row.matchCondition).map(([field, value]) => ({ field, value }))
  })
  editorVisible.value = true
}

function openDetail(row: UnifiedVoucherTemplate) { detailRow.value = row; detailVisible.value = true }

async function openChanges(row: UnifiedVoucherTemplate) {
  const requestId = ++changeRequestId
  const generation = tenantQueryContext.generation
  const tenant = tenantCode()
  const isCurrent = () => requestId === changeRequestId && generation === tenantQueryContext.generation
    && tenant === tenantCode()
  changeRows.value = []
  changesVisible.value = true
  changesLoading.value = true
  try {
    const records = await listUnifiedVoucherTemplateChanges(row.templateId, tenant)
    if (isCurrent()) changeRows.value = records
  } catch (error) {
    if (isCurrent()) ElMessage.error(getApiErrorMessage(error, '变更记录加载失败'))
  } finally {
    if (requestId === changeRequestId) changesLoading.value = false
  }
}

let snapshotRequestId = 0
async function openSnapshots(row: UnifiedVoucherTemplate) {
  const requestId = ++snapshotRequestId
  const generation = tenantQueryContext.generation
  const tenant = tenantCode()
  const isCurrent = () => requestId === snapshotRequestId && generation === tenantQueryContext.generation
    && tenant === tenantCode() && snapshotsVisible.value
  snapshotRows.value = []
  snapshotsVisible.value = true
  snapshotsLoading.value = true
  try {
    const records = await listUnifiedVoucherTemplateSnapshots(row.templateId, tenant)
    if (isCurrent()) snapshotRows.value = records
  } catch (error) {
    if (isCurrent()) ElMessage.error(getApiErrorMessage(error, '生成记录加载失败'))
  } finally {
    if (requestId === snapshotRequestId) snapshotsLoading.value = false
  }
}

async function archive(row: UnifiedVoucherTemplate) {
  if (!canManage.value || row.archived) return
  const tenant = tenantCode()
  const generation = tenantQueryContext.generation
  await ElMessageBox.confirm(`归档后“${row.templateName}”不再用于生成新凭证，确认归档？`, '归档确认', { type: 'warning' })
  if (generation !== tenantQueryContext.generation || tenant !== tenantCode() || !hasStoredPermission('voucher_template:manage')) return
  try { await archiveUnifiedVoucherTemplate(row.templateId, tenant); ElMessage.success('模板已归档'); await load() }
  catch (error) { ElMessage.error(getApiErrorMessage(error, '模板归档失败')) }
}

function onTemplateTypeChange() {
  if (form.templateType === 'MANUAL') { form.businessModule = '凭证'; form.businessType = '手工凭证' }
  else { form.businessModule = '固定资产'; form.businessType = '资产入账' }
  resetSubjectRoles()
}

function onModuleChange() { form.businessType = businessTypesForModule.value[0] || ''; resetSubjectRoles() }
function resetSubjectRoles() { form.subjectMappings = [{ role: '', direction: '', subjectCode: '' }]; form.matchConditions = [] }
function addSubjectMapping() { form.subjectMappings.push({ role: '', direction: '', subjectCode: '' }) }
function removeSubjectMapping(index: number) { form.subjectMappings.splice(index, 1) }
function resetFilters() { Object.assign(filters, { templateType: '', businessModule: '', businessType: '', status: '', keyword: '' }) }

function toRecord<T extends { [key: string]: string }>(items: T[], key: keyof T, value: keyof T) {
  return Object.fromEntries(items.filter((item) => item[key] && item[value]).map((item) => [item[key], item[value]]))
}

async function submit() {
  if (!canManage.value || !hasStoredPermission('voucher_template:manage')) return
  if (!form.templateName || !form.businessModule || !form.businessType) { ElMessage.warning('请完整填写模板基本信息'); return }
  if (form.subjectMappings.some((item) => !item.role || !item.direction || !item.subjectCode)) { ElMessage.warning('请完整配置科目映射、借贷方向和科目'); return }
  const roles = form.subjectMappings.map((item) => item.role)
  if (new Set(roles).size !== roles.length) { ElMessage.warning('同一凭证用途只能配置一个科目'); return }
  const payload: UnifiedVoucherTemplatePayload = {
    tenantCode: tenantCode(), templateName: form.templateName, templateType: form.templateType,
    businessModule: form.businessModule, businessType: form.businessType, defaultTemplate: form.defaultTemplate,
    autoGenerateOnSave: form.templateType === 'BUSINESS' && form.autoGenerateOnSave,
    subjectMapping: toRecord(form.subjectMappings, 'role', 'subjectCode'),
    subjectDirectionMapping: toRecord(form.subjectMappings, 'role', 'direction'),
    dimensionMapping: toRecord(form.dimensionMappings, 'source', 'target'),
    matchCondition: toRecord(form.matchConditions, 'field', 'value')
  }
  saving.value = true
  try {
    if (editingId.value) await updateUnifiedVoucherTemplate(editingId.value, payload)
    else await createUnifiedVoucherTemplate(payload)
    editorVisible.value = false
    ElMessage.success('凭证模板已保存')
    await load()
  } catch (error) { ElMessage.error(getApiErrorMessage(error, '凭证模板保存失败')) }
  finally { saving.value = false }
}

function mappingText(mapping: Record<string, string>, emptyText = '未配置') {
  const entries = Object.entries(mapping || {})
  return entries.length ? entries.map(([key, value]) => `${mappingKeyText(key)}：${subjectText(value) || value}`).join('；') : emptyText
}

function subjectMappingText(row: Pick<UnifiedVoucherTemplate | VoucherGenerationSnapshotRecord, 'subjectMapping' | 'subjectDirectionMapping'>, emptyText = '未配置') {
  const entries = Object.entries(row.subjectMapping || {})
  if (!entries.length) return emptyText
  return entries.map(([key, value]) => {
    const direction = directionText(row.subjectDirectionMapping?.[key] || defaultDirectionForRole(key))
    return `${mappingKeyText(key)}（${direction}）：${subjectText(value) || value}`
  }).join('；')
}

function directionText(direction: string) {
  return direction === 'DEBIT' ? '借方' : direction === 'CREDIT' ? '贷方' : '未设置'
}

function defaultDirectionForRole(role: string): 'DEBIT' | 'CREDIT' | '' {
  if (role.includes('贷方') || role.includes('累计折旧') || role.includes('收入') || role.includes('转出')) return 'CREDIT'
  if (role.includes('借方') || role.includes('费用') || role.includes('资产') || role.includes('资金') || role.includes('转入')) return 'DEBIT'
  if (role.includes('对方科目')) return ''
  return ''
}
function mappingKeyText(key: string) {
  const option = subjectRoles.value.find((item) => item.value === key)
  if (option) return option.label
  if (Object.values(roleOptions).some((roles) => roles.includes(key))) return key
  if (key.startsWith('折旧费用:部门:')) {
    const code = key.replace('折旧费用:部门:', '')
    const value = departmentValues.value.find((item) => item.valueCode === code)
    return value ? `折旧费用 / 部门：${value.valueName}` : `折旧费用 / 部门：${code}`
  }
  if (key.startsWith('折旧费用:组织层级:')) {
    const id = Number(key.replace('折旧费用:组织层级:', ''))
    const group = departmentGroups.value.find((item) => item.id === id)
    return group ? `折旧费用 / 组织层级：${group.groupName}` : key
  }
  return key
}
function subjectText(subjectCode: string) {
  const subject = subjects.value.find((item) => item.subjectCode === subjectCode)
  return subject ? `${subject.subjectCode} ${subject.subjectName}` : ''
}
function formatTime(value: string) { return value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '-' }

watch(templatePane, (pane) => {
  if (pane === 'formal') formalOpened.value = true
})
watch(() => [route.query.module, route.query.type] as const, () => {
  filters.businessModule = shortcutModule.value
  filters.businessType = shortcutType.value
}, { immediate: true })

onMounted(async () => { await Promise.all([load(), loadReferences()]) })
</script>

<style scoped>
.voucher-template-page { width: 100%; min-width: 0; max-width: 100%; overflow: hidden; }
.voucher-template-page :deep(.el-table) { width: 100%; max-width: 100%; }
.voucher-template-page .filter-bar { display: flex; flex-wrap: wrap; align-items: flex-end; }
.filter-select { width: 150px; }
.two-columns { display: grid; grid-template-columns: 1fr 1fr; gap: 0 20px; }
.form-section-title { margin: 18px 0 10px; font-size: 15px; }
.section-help { margin-bottom: 10px; }
.mapping-row { display: grid; grid-template-columns: minmax(180px, 0.8fr) minmax(280px, 1.4fr) 72px; gap: 10px; margin-bottom: 10px; align-items: center; }
.subject-mapping-row { grid-template-columns: minmax(180px, 0.9fr) 120px minmax(260px, 1.4fr) 72px; }
.mapping-header { color: #6b7280; font-size: 13px; margin-bottom: 6px; align-items: center; }
.section-add-button { margin-top: 2px; }
.empty-inline { padding: 10px 12px; margin-bottom: 10px; color: #6b7280; background: #f5f7fa; border: 1px solid #e5e7eb; }
@media (max-width: 800px) {
  .voucher-template-page .filter-bar :deep(.el-form-item) { margin-right: 10px; }
  .two-columns { grid-template-columns: 1fr; }
  .mapping-row { grid-template-columns: 1fr; }
  .subject-mapping-row { grid-template-columns: 1fr; }
}
</style>
