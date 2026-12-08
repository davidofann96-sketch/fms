<template>
  <section class="external-workspace">
    <header class="workspace-header">
      <div>
        <span class="eyebrow">编码对应关系</span>
        <h2>编码映射</h2>
        <p>把外部编码映射到本企业辅助核算值，并保留历史引用。</p>
      </div>
      <div class="row-actions">
        <el-button :loading="loading" @click="load">刷新</el-button>
        <el-button v-if="canManageMapping" type="primary" @click="openCreate">新增映射</el-button>
      </div>
    </header>

    <div class="help-row">
      <div>
        <strong>操作指南</strong>
        <span>处理顺序：建议 → 人工确认 → 生效；未知编码默认阻断，修复映射后到异常处理页重处理。</span>
      </div>
      <el-button link type="primary" @click="helpVisible = true">查看帮助</el-button>
    </div>

    <el-form class="filter-bar" :inline="true" :model="filters" @submit.prevent>
      <el-form-item label="来源系统">
        <el-select v-model="filters.source" clearable filterable placeholder="全部来源" class="filter-control">
          <el-option v-for="option in sourceOptions" :key="option.source" :label="`${option.systemName}（${option.source}）`" :value="option.source" />
        </el-select>
      </el-form-item>
      <el-form-item label="维度类型">
        <el-select v-model="filters.dimensionType" clearable filterable placeholder="全部维度类型">
          <el-option v-for="item in dimensionTypes" :key="item.dimCode" :label="item.displayName" :value="item.dimCode" />
        </el-select>
      </el-form-item>
      <el-form-item label="状态">
        <el-select v-model="filters.status" clearable filterable placeholder="全部状态">
          <el-option label="待人工确认" value="PENDING_CONFIRMATION" />
          <el-option label="生效" value="ACTIVE" />
          <el-option label="已停用" value="RETIRED" />
        </el-select>
      </el-form-item>
      <el-form-item label="关键词">
        <el-input v-model.trim="filters.keyword" clearable placeholder="外部编码或名称" />
      </el-form-item>
      <el-form-item>
        <el-button @click="resetFilters">重置</el-button>
      </el-form-item>
    </el-form>

    <el-alert v-if="errorMessage" type="error" show-icon :closable="false" :title="errorMessage" />

    <el-table v-loading="loading" :data="filteredRows" border row-key="mappingId" empty-text="暂无编码映射">
      <el-table-column prop="source" label="来源系统" min-width="150" />
      <el-table-column label="维度类型" width="150"><template #default="{ row }">{{ dimensionName(row.dimensionType) }}</template></el-table-column>
      <el-table-column prop="externalCode" label="外部编码" min-width="140" />
      <el-table-column prop="externalName" label="外部名称" min-width="160" />
      <el-table-column label="本企业辅助核算值" min-width="190"><template #default="{ row }">{{ targetValueName(row.targetValueId) }}</template></el-table-column>
      <el-table-column label="状态" width="110"><template #default="{ row }"><el-tag :type="mappingStatusTag(row.status)">{{ mappingStatusLabel(row.status) }}</el-tag></template></el-table-column>
      <el-table-column prop="matchMethod" label="匹配方式" width="120">
        <template #default="{ row }">{{ matchMethodLabel(row.matchMethod) }}</template>
      </el-table-column>
      <el-table-column label="引用情况" width="100"><template #default="{ row }">{{ row.referenceCount ?? 0 }} 条</template></el-table-column>
      <el-table-column prop="updatedAt" label="更新时间" min-width="170" />
       <el-table-column label="操作" width="330" fixed="right">
         <template #default="{ row }">
           <div class="row-actions">
              <el-button v-if="canManageMapping" size="small" link type="primary" @click="openDetail(row)">查看</el-button>
              <el-button v-if="canManageMapping && row.status === 'PENDING_CONFIRMATION'" size="small" link type="warning" :loading="confirmingMappingId === row.mappingId" @click="confirmMapping(row)">确认并生效</el-button>
              <el-button v-if="canManageMapping && row.status !== 'RETIRED'" size="small" link type="primary" @click="openEdit(row)">{{ row.status === 'PENDING_CONFIRMATION' ? '修改建议' : '修改/替代' }}</el-button>
              <el-button v-if="canManageMapping" size="small" link @click="openReferences(row)">引用记录</el-button>
              <el-button v-if="canManageMapping && row.status === 'ACTIVE'" size="small" link type="warning" @click="deactivate(row)">停用</el-button>
           </div>
         </template>
       </el-table-column>
    </el-table>

    <el-drawer v-model="helpVisible" title="处理规则：编码映射帮助与操作指南" size="500px">
      <p class="drawer-intro">三层帮助：字段旁提示说明编码与目标；本面板说明处理示例；本页操作指南说明阻断、权限和历史。</p>
      <p class="drawer-intro">编码映射用于把外部系统的稳定编码转换为本企业已维护的辅助核算值。</p>
      <section class="help-section">
        <h3>建议与确认</h3>
        <p>建议示例：名称唯一匹配只生成建议，不能直接生效；未知编码默认阻断，不会自动创建主数据。</p>
        <p>确认示例：有权限财务人员核对目标辅助核算值后点击“确认并生效”；确认前不得用于制证或重处理。</p>
      </section>
      <section class="help-section">
        <h3>停用与重处理</h3>
        <p>停用示例：停用只阻止后续新单据使用，历史凭证仍可追溯。</p>
        <p>重处理示例：修复配置后，到异常处理页重处理原不可变载荷，并产生新的操作审计。</p>
      </section>
      <section class="help-section">
        <h3>页面级规则</h3>
        <p>权限与历史：编码映射管理权限控制新增、修改、确认、停用和引用查看；引用记录保留，不能硬删除。</p>
        <p>映射变化只影响后续接受版本，历史凭证继续使用保存的映射快照。</p>
      </section>
    </el-drawer>

    <el-drawer v-model="detailVisible" title="编码映射详情" size="560px">
      <template v-if="selectedMapping">
        <el-descriptions :column="1" border>
          <el-descriptions-item label="来源系统">{{ selectedMapping.source }}</el-descriptions-item>
          <el-descriptions-item label="维度类型">{{ dimensionName(selectedMapping.dimensionType) }}</el-descriptions-item>
          <el-descriptions-item label="外部编码">{{ selectedMapping.externalCode }}</el-descriptions-item>
          <el-descriptions-item label="外部名称">{{ selectedMapping.externalName }}</el-descriptions-item>
          <el-descriptions-item label="本企业辅助核算值">{{ targetValueName(selectedMapping.targetValueId) }}</el-descriptions-item>
          <el-descriptions-item label="状态">{{ mappingStatusLabel(selectedMapping.status) }}</el-descriptions-item>
          <el-descriptions-item label="匹配方式">{{ matchMethodLabel(selectedMapping.matchMethod) }}</el-descriptions-item>
          <el-descriptions-item label="建议依据">{{ selectedMapping.suggestionReason || '人工维护' }}</el-descriptions-item>
          <el-descriptions-item label="确认人">{{ selectedMapping.confirmedBy || '-' }}</el-descriptions-item>
          <el-descriptions-item label="确认时间">{{ selectedMapping.confirmedAt || '-' }}</el-descriptions-item>
          <el-descriptions-item label="历史引用">{{ selectedMapping.referenceCount ?? 0 }} 条</el-descriptions-item>
           <el-descriptions-item label="创建时间">{{ selectedMapping.createdAt || '-' }}</el-descriptions-item>
           <el-descriptions-item label="更新时间">{{ selectedMapping.updatedAt || '-' }}</el-descriptions-item>
         </el-descriptions>
         <el-alert v-if="selectedMapping.status === 'PENDING_CONFIRMATION'" class="detail-alert" title="当前仅为待人工确认建议，确认前不会用于制证或重处理。" type="warning" :closable="false" show-icon />
         <div class="drawer-actions">
            <el-button v-if="canManageMapping && selectedMapping.status === 'PENDING_CONFIRMATION'" type="warning" :loading="confirmingMappingId === selectedMapping.mappingId" @click="confirmMapping(selectedMapping)">确认并生效</el-button>
            <el-button v-if="canManageMapping && selectedMapping.status !== 'RETIRED'" type="primary" @click="openEdit(selectedMapping)">{{ selectedMapping.status === 'PENDING_CONFIRMATION' ? '修改建议' : '修改/替代' }}</el-button>
            <el-button v-if="canManageMapping" @click="openReferences(selectedMapping)">引用记录</el-button>
            <el-button v-if="canManageMapping && selectedMapping.status === 'ACTIVE'" type="warning" @click="deactivate(selectedMapping)">停用</el-button>
         </div>
       </template>
      <template #footer>
        <el-button @click="detailVisible = false">关闭</el-button>
      </template>
    </el-drawer>

    <el-drawer v-model="referencesVisible" title="历史引用" size="760px">
      <el-table v-loading="referencesLoading" :data="references" border empty-text="暂无历史引用">
        <el-table-column prop="source" label="来源系统" width="140" />
        <el-table-column prop="sourceNo" label="外部单据编号" min-width="160" />
        <el-table-column label="外部版本" width="100"><template #default="{ row }">{{ row.sourceVersion ? `V${row.sourceVersion}` : '-' }}</template></el-table-column>
        <el-table-column prop="voucherId" label="凭证编号" width="110" />
        <el-table-column prop="createdAt" label="引用时间" min-width="170" />
        <el-table-column prop="description" label="说明" min-width="180" />
      </el-table>
      <template #footer>
        <el-button @click="referencesVisible = false">关闭</el-button>
      </template>
     </el-drawer>

     <el-dialog v-model="editorVisible" :title="editingMappingId ? '修改/替代编码映射' : '新增编码映射'" width="620px" :close-on-click-modal="false">
       <el-alert v-if="editingMappingId && editingMappingStatus === 'PENDING_CONFIRMATION'" title="待确认建议可修改目标，保存后仍需确认并生效。" type="warning" :closable="false" show-icon />
       <el-alert v-else-if="editingMappingId" title="修改/替代会创建新的映射快照，历史引用不被改写。" type="info" :closable="false" show-icon />
       <el-form :model="form" label-width="130px" class="editor-form">
        <el-form-item label="来源系统" required>
         <el-select v-model="form.source" filterable allow-create default-first-option class="form-control" placeholder="选择或输入来源系统">
           <el-option v-for="option in sourceOptions" :key="option.source" :label="`${option.systemName}（${option.source}）`" :value="option.source" />
         </el-select>
         <small class="field-help">来源系统决定外部编码来自哪个系统，便于区分同名编码。</small>
         </el-form-item>
        <el-form-item label="维度类型" required><el-select v-model="form.dimensionType" filterable class="form-control" placeholder="选择维度类型" @change="form.targetValueId = ''"><el-option v-for="item in dimensionTypes" :key="item.dimCode" :label="item.displayName" :value="item.dimCode" /></el-select><small class="field-help">维度类型决定去哪个本企业辅助核算目录查找目标资料。</small></el-form-item>
        <el-form-item label="外部编码" required><el-input v-model.trim="form.externalCode" /><small class="field-help">外部编码是匹配键；未知编码会阻断，名称只用于生成待确认建议。</small></el-form-item>
        <el-form-item label="外部名称" required><el-input v-model.trim="form.externalName" /><small class="field-help">名称用于辅助形成建议，不会绕过人工确认直接生效。</small></el-form-item>
        <el-form-item label="本企业辅助核算值" required><el-select v-model="form.targetValueId" filterable class="form-control" placeholder="选择本企业辅助核算值"><el-option v-for="item in candidateValues" :key="item.id" :label="`${item.valueCode} - ${item.valueName}`" :value="item.id">{{ auxiliaryValueOptionLabel(item, ' - ') }}</el-option></el-select><small class="field-help">目标辅助核算值确认后影响后续新单据，历史凭证继续使用映射快照。</small></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editorVisible = false">取消</el-button>
         <el-button v-if="canManageMapping" type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  type AuxiliaryType,
   type AuxiliaryValue,
   confirmExternalCodeMapping,
   createExternalCodeMapping,
  getApiErrorMessage,
  getExternalCodeMappingDetail,
  listAuxiliaryTypes,
  listAuxiliaryValues,
  listExternalCodeMappingReferences,
  listExternalCodeMappingSources,
  listExternalCodeMappings,
  retireExternalCodeMapping,
  updateExternalCodeMapping,
  type ExternalCodeMappingRecord,
  type ExternalCodeMappingReferenceRecord,
  type ExternalCodeMappingSourceOption
} from '../api/p1'
import { auxiliaryValueOptionLabel } from '../utils/auxiliary-value-option-label'
import { hasStoredPermission } from '../utils/stored-permission'

const loading = ref(false)
const saving = ref(false)
const errorMessage = ref('')
const rows = ref<ExternalCodeMappingRecord[]>([])
const sourceOptions = ref<ExternalCodeMappingSourceOption[]>([])
const dimensionTypes = ref<AuxiliaryType[]>([])
const valuesByDimension = ref<Record<string, AuxiliaryValue[]>>({})
const filters = reactive({ source: '', dimensionType: '', status: '', keyword: '' })
const helpVisible = ref(false)
const detailVisible = ref(false)
const referencesVisible = ref(false)
const editorVisible = ref(false)
const referencesLoading = ref(false)
const references = ref<ExternalCodeMappingReferenceRecord[]>([])
const selectedMapping = ref<ExternalCodeMappingRecord | null>(null)
const editingMappingId = ref<number | null>(null)
const editingMappingStatus = ref<string | null>(null)
const confirmingMappingId = ref<number | null>(null)
const form = reactive({ source: '', dimensionType: '', externalCode: '', externalName: '', targetValueId: '' })
const canManageMapping = computed(() => hasStoredPermission('external:code_mapping:manage'))
const candidateValues = computed(() => valuesByDimension.value[form.dimensionType] || [])

const filteredRows = computed(() => {
  const keyword = filters.keyword.toLowerCase()
  return rows.value.filter((row) => {
    if (filters.source && row.source !== filters.source) return false
    if (filters.dimensionType && !row.dimensionType.toLowerCase().includes(filters.dimensionType.toLowerCase())) return false
    if (filters.status && row.status !== filters.status) return false
    if (keyword && !`${row.externalCode} ${row.externalName}`.toLowerCase().includes(keyword)) return false
    return true
  })
})

function resetFilters() {
  filters.source = ''
  filters.dimensionType = ''
  filters.status = ''
  filters.keyword = ''
}

function resetForm(row?: ExternalCodeMappingRecord) {
  form.source = row?.source || ''
  form.dimensionType = row?.dimensionType || ''
  form.externalCode = row?.externalCode || ''
  form.externalName = row?.externalName || ''
  form.targetValueId = row?.targetValueId || ''
}

async function load() {
  loading.value = true
  errorMessage.value = ''
  try {
    const tenantCode = window.localStorage.getItem('fms_tenant') || ''
    const [mappingResult, sourceResult, typeResult] = await Promise.all([
      listExternalCodeMappings(),
      listExternalCodeMappingSources(),
      tenantCode ? listAuxiliaryTypes(tenantCode) : Promise.resolve([])
    ])
    rows.value = mappingResult
    sourceOptions.value = sourceResult
    dimensionTypes.value = typeResult.filter((item) => item.enabled)
    if (tenantCode) {
      const values = await Promise.all(dimensionTypes.value.map(async (item) => [
        item.dimCode,
        (await listAuxiliaryValues(tenantCode, item.dimCode)).values.filter((value) => value.enabled)
      ] as const))
      valuesByDimension.value = Object.fromEntries(values)
    }
  } catch (error) {
    errorMessage.value = getApiErrorMessage(error, '编码映射加载失败')
  } finally {
    loading.value = false
  }
}

function openCreate() {
  editingMappingId.value = null
  editingMappingStatus.value = null
  resetForm()
  editorVisible.value = true
}

function openEdit(row: ExternalCodeMappingRecord) {
  if (row.status === 'RETIRED') return
  editingMappingId.value = row.mappingId
  editingMappingStatus.value = row.status || null
  resetForm(row)
  editorVisible.value = true
}

async function openDetail(row: ExternalCodeMappingRecord) {
  selectedMapping.value = row
  detailVisible.value = true
  try {
    selectedMapping.value = await getExternalCodeMappingDetail(row.mappingId)
  } catch (error) {
    ElMessage.warning(`详情接口暂不可用，已展示列表快照：${getApiErrorMessage(error, '请求失败')}`)
  }
}

async function openReferences(row: ExternalCodeMappingRecord) {
  selectedMapping.value = row
  referencesVisible.value = true
  referencesLoading.value = true
  try {
    references.value = await listExternalCodeMappingReferences(row.mappingId)
  } catch (error) {
    references.value = []
    ElMessage.error(getApiErrorMessage(error, '历史引用加载失败'))
  } finally {
    referencesLoading.value = false
  }
}

async function save() {
  if (!form.source || !form.dimensionType || !form.externalCode || !form.externalName || !form.targetValueId) {
    ElMessage.warning('请补充来源系统、维度类型、外部编码、外部名称和辅助核算值')
    return
  }
  saving.value = true
  try {
    const payload = { ...form }
    const mappingId = editingMappingId.value
    let saved: ExternalCodeMappingRecord
    if (mappingId) {
      saved = await updateExternalCodeMapping(mappingId, payload)
    } else {
      saved = await createExternalCodeMapping(payload)
    }
    if (mappingId && selectedMapping.value?.mappingId === mappingId) selectedMapping.value = saved
    editorVisible.value = false
    await load()
    ElMessage.success(mappingId ? '映射已更新' : '映射已创建')
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '编码映射保存失败'))
  } finally {
    saving.value = false
  }
}

async function confirmMapping(row: ExternalCodeMappingRecord) {
  if (row.status !== 'PENDING_CONFIRMATION') return
  try {
    await ElMessageBox.confirm(
      `确认将外部编码“${row.externalCode}”映射到“${targetValueName(row.targetValueId)}”并生效吗？`,
      '确认编码映射',
      { type: 'warning' }
    )
    confirmingMappingId.value = row.mappingId
    const confirmed = await confirmExternalCodeMapping(row.mappingId)
    if (selectedMapping.value?.mappingId === row.mappingId) selectedMapping.value = confirmed
    await load()
    ElMessage.success('映射已确认并生效')
  } catch (error) {
    if (error === 'cancel' || error === 'close') return
    ElMessage.error(getApiErrorMessage(error, '编码映射确认失败'))
  } finally {
    confirmingMappingId.value = null
  }
}

async function deactivate(row: ExternalCodeMappingRecord) {
  if (row.status !== 'ACTIVE') return
  try {
    await ElMessageBox.confirm(`确认停用外部编码“${row.externalCode}”吗？历史引用不会被删除。`, '停用编码映射', { type: 'warning' })
    await retireExternalCodeMapping(row.mappingId)
    await load()
    ElMessage.success('映射已停用')
  } catch (error) {
    if (error === 'cancel' || error === 'close') return
    ElMessage.error(getApiErrorMessage(error, '编码映射停用失败'))
  }
}

function matchMethodLabel(value?: string) {
  const labels: Record<string, string> = { EXACT: '精确匹配', PREFIX: '前缀匹配', MANUAL: '人工维护' }
  return (value && labels[value]) || value || '人工维护'
}

function dimensionName(value: string) {
  return dimensionTypes.value.find((item) => item.dimCode === value)?.displayName || value || '-'
}

function targetValueName(id: string) {
  const value = Object.values(valuesByDimension.value).flat().find((item) => item.id === id)
  return value ? `${value.valueCode} - ${value.valueName}` : `辅助核算值 #${id}`
}

function mappingStatusLabel(value?: string) {
  return ({ PENDING_CONFIRMATION: '待人工确认', ACTIVE: '生效', RETIRED: '已停用' }[value || ''] || '生效')
}

function mappingStatusTag(value?: string) {
  return value === 'RETIRED' ? 'info' : value === 'PENDING_CONFIRMATION' ? 'warning' : 'success'
}

onMounted(() => {
  void load()
})
</script>

<style scoped>
.external-workspace { display: flex; flex-direction: column; gap: 16px; }
.workspace-header { display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; }
.workspace-header h2 { margin: 4px 0 6px; }
.workspace-header p { margin: 0; color: var(--el-text-color-secondary); }
.eyebrow { color: var(--el-color-primary); font-size: 11px; letter-spacing: 0.14em; }
.row-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; }
.help-row { display: flex; align-items: center; justify-content: space-between; padding: 10px 14px; border: 1px solid var(--el-border-color-light); border-radius: 6px; color: var(--el-text-color-secondary); }
.filter-bar { padding: 14px 14px 0; border: 1px solid var(--el-border-color-light); border-radius: 6px; }
 .filter-control { width: 210px; }
 .drawer-intro { color: var(--el-text-color-secondary); line-height: 1.7; }
 .help-section { padding: 12px 0; border-top: 1px solid var(--el-border-color-lighter); }
 .help-section h3 { margin: 0 0 6px; color: var(--el-text-color-primary); font-size: 15px; }
 .help-section p { margin: 5px 0; color: var(--el-text-color-regular); line-height: 1.7; }
 .detail-alert { margin-top: 16px; }
 .drawer-actions { display: flex; gap: 8px; margin-top: 18px; }
 .editor-form { padding-top: 12px; }
 .form-control { width: 100%; }
 .field-help { display: block; margin-top: 4px; color: var(--el-text-color-secondary); font-size: 12px; line-height: 1.5; }
 </style>
