<template>
  <section v-if="canView" class="page-stack">
    <el-form class="filter-bar formal-filters" inline @submit.prevent="refresh">
      <el-form-item label="适用模块">
        <el-select v-model="filters.module" clearable placeholder="全部" @change="filters.type = ''">
          <el-option v-for="module in Object.keys(formalBusinesses)" :key="module" :label="module" :value="module" />
        </el-select>
      </el-form-item>
      <el-form-item v-if="filters.module" label="适用业务">
        <el-select v-model="filters.type" clearable placeholder="全部">
          <el-option v-for="type in formalBusinesses[filters.module]" :key="type" :label="type" :value="type" />
        </el-select>
      </el-form-item>
      <el-form-item label="关键词">
        <el-input v-model.trim="filters.keyword" clearable placeholder="模板名称或凭证类型" />
      </el-form-item>
      <el-button @click="Object.assign(filters, emptyFilters)">重置</el-button>
      <el-button native-type="submit" :loading="loading">刷新</el-button>
    </el-form>

    <h3>本企模板</h3>
    <el-table v-loading="loading" :data="filteredTemplates" row-key="templateId" border empty-text="暂无符合条件的本企模板">
      <el-table-column prop="definition.templateName" label="模板名称" min-width="155" />
      <el-table-column prop="definition.voucherTypeCode" label="凭证类型" min-width="110" />
      <el-table-column label="适用业务" min-width="140">
        <template #default="{ row }">{{ businessLabel(row.definition) }}</template>
      </el-table-column>
      <el-table-column prop="templateVersionNo" label="当前版号" min-width="100" />
      <el-table-column label="平台来源" min-width="130">
        <template #default="{ row }">预置 {{ row.sourcePreset.presetId }} · 第 {{ row.sourcePreset.sourceVersionNo }} 版</template>
      </el-table-column>
      <el-table-column label="操作" width="174" fixed="right">
        <template #default="{ row }">
          <div class="row-actions">
            <el-button size="small" @click="openHistory(row)">版本详情</el-button>
            <el-button v-if="canManage" size="small" @click="openEditor(row)">编辑</el-button>
          </div>
        </template>
      </el-table-column>
    </el-table>

    <h3>可采用的平台模板</h3>
    <el-alert v-if="pending && canManage" type="warning" :closable="false" show-icon>
      <template #default>
        <span>“{{ pending.label }}”第 {{ pending.payload.sourceVersionNo }} 版的采用结果待确认。</span>
        <el-button size="small" :loading="adopting" @click="submitAdoption">重试原采用请求</el-button>
      </template>
    </el-alert>
    <el-table v-loading="loading" :data="filteredPresets" row-key="presetId" border empty-text="暂无符合条件的可采用平台模板">
      <el-table-column prop="definition.templateName" label="模板名称" min-width="155" />
      <el-table-column prop="templateCode" label="模板编码" min-width="130" />
      <el-table-column label="平台版本" min-width="120">
        <template #default="{ row }">第 {{ row.sourceVersionNo }} 版 · {{ row.versionCode }}</template>
      </el-table-column>
      <el-table-column prop="definition.voucherTypeCode" label="凭证类型" min-width="110" />
      <el-table-column label="摘要" min-width="140" show-overflow-tooltip>
        <template #default="{ row }">{{ row.definition.summaryText || '沿用业务摘要' }}</template>
      </el-table-column>
      <el-table-column label="适用业务" min-width="140">
        <template #default="{ row }">{{ businessLabel(row.definition) }}</template>
      </el-table-column>
      <el-table-column v-if="canManage" label="操作" width="104" fixed="right">
        <template #default="{ row }">
          <el-button size="small" :disabled="!!pending || loading" @click="startAdoption(row)">采用</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="historyVisible" title="模板版本详情" width="min(620px, 94vw)">
      <el-form inline @submit.prevent="readVersion">
        <el-form-item label="查询版号">
          <el-input v-model.trim="versionQuery" inputmode="numeric" maxlength="19" :disabled="versionLoading" />
        </el-form-item>
        <el-button native-type="submit" :loading="versionLoading">查看</el-button>
      </el-form>
      <el-descriptions v-if="version" :column="1" border>
        <el-descriptions-item label="模板名称">{{ version.definition.templateName }}</el-descriptions-item>
        <el-descriptions-item label="企业版号">{{ version.templateVersionNo }}</el-descriptions-item>
        <el-descriptions-item label="凭证类型">{{ version.definition.voucherTypeCode }}</el-descriptions-item>
        <el-descriptions-item label="摘要">{{ version.definition.summaryText || '沿用业务摘要' }}</el-descriptions-item>
        <el-descriptions-item label="布局">标准布局</el-descriptions-item>
        <el-descriptions-item label="适用业务">{{ businessLabel(version.definition) }}</el-descriptions-item>
        <el-descriptions-item label="平台来源">
          预置 {{ version.sourcePreset.presetId }} · 第 {{ version.sourcePreset.sourceVersionNo }} 版 · 修订 {{ version.sourcePreset.sourceRevision }}
        </el-descriptions-item>
      </el-descriptions>
      <template #footer><el-button @click="historyVisible = false">关闭</el-button></template>
    </el-dialog>

    <el-dialog v-model="editorVisible" title="编辑正式业务凭证模板" width="min(620px, 94vw)"
      :close-on-click-modal="false" :close-on-press-escape="!saving" :show-close="!saving">
      <el-form label-position="top" :disabled="saving || !canManage" @submit.prevent="save">
        <el-form-item label="模板名称" required>
          <el-input v-model.trim="editor.name" />
        </el-form-item>
        <el-form-item label="凭证类型" required>
          <el-select v-if="voucherTypes.length" v-model="editor.voucherType" filterable allow-create>
            <el-option v-for="type in voucherTypes" :key="type.typeCode" :label="type.typeName" :value="type.typeCode" />
          </el-select>
          <el-input v-else v-model.trim="editor.voucherType" placeholder="凭证类型编码" />
        </el-form-item>
        <el-form-item label="摘要">
          <el-input v-model="editor.summary" type="textarea" placeholder="留空时沿用业务摘要" />
        </el-form-item>
        <el-form-item label="布局"><span>标准布局</span></el-form-item>
        <el-form-item label="适用模块">
          <el-select v-model="editor.module" clearable placeholder="不限定" @change="editor.type = ''">
            <el-option v-for="module in Object.keys(formalBusinesses)" :key="module" :label="module" :value="module" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="editor.module" label="适用业务" required>
          <el-select v-model="editor.type" placeholder="请选择">
            <el-option v-for="type in formalBusinesses[editor.module]" :key="type" :label="type" :value="type" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="saving" @click="editorVisible = false">取消</el-button>
        <el-button v-if="canManage" type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script lang="ts">
import type { FormalVoucherAdoption as PendingAdoption } from '../api/p1'

const adoptionInDocument = new Map<string, PendingAdoption>()
</script>

<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, shallowRef, watch } from 'vue'
import { isAxiosError } from 'axios'
import { ElMessage } from 'element-plus'
import {
  adoptFormalVoucherPreset, getApiErrorMessage, getFormalVoucherTemplateVersion, listFormalVoucherPresets,
  listFormalVoucherTemplates, listVoucherTypes, updateFormalVoucherTemplate, type FormalVoucherAdoption,
  type FormalVoucherDefinitionInput, type FormalVoucherPresetOption, type FormalVoucherTemplateView
} from '../api/p1'
import { CROSS_SESSION_STORAGE_KEY } from '../utils/cross-tenant-session'
import { hasStoredPermission } from '../utils/stored-permission'
import { tenantQueryContext } from '../utils/tenant-query-context'

const props = defineProps<{
  active: boolean
  businessOptions: Record<string, string[]>
  shortcutModule: string
  shortcutType: string
}>()
const formalBusinesses = computed<Record<string, string[]>>(() => {
  const { 固定资产 = [], 资金管理 = [] } = props.businessOptions
  return { 固定资产, 资金管理 }
})
const emptyFilters = { module: '', type: '', keyword: '' }
const filters = reactive({ ...emptyFilters })
const templates = ref<FormalVoucherTemplateView[]>([])
const presets = ref<FormalVoucherPresetOption[]>([])
const loading = ref(false)
const pending = shallowRef<{ scope: string; storageKey: string; label: string; payload: FormalVoucherAdoption } | null>(null)
const adopting = ref(false)
const historyVisible = ref(false)
const historyRow = shallowRef<FormalVoucherTemplateView | null>(null)
const versionQuery = ref('')
const version = ref<FormalVoucherTemplateView | null>(null)
const versionLoading = ref(false)
const editorVisible = ref(false)
const editing = shallowRef<FormalVoucherTemplateView | null>(null)
const editor = reactive({ name: '', voucherType: '', summary: '', module: '', type: '' })
const voucherTypes = ref<{ typeCode: string; typeName: string }[]>([])
const saving = ref(false)
const storage = window.localStorage
let alive = true
let loadSequence = 0
let editorSequence = 0
let versionSequence = 0

function currentScope(manage = false) {
  const tenant = storage.getItem('fms_tenant')
  const login = storage.getItem('fms_login_instance')
  if (!alive || tenantQueryContext.changing || !tenant || tenant === 'system' || !login
    || !storage.getItem('fms_token') || !hasStoredPermission('voucher_template:view')
    || (manage && !hasStoredPermission('voucher_template:manage'))) return null
  return JSON.stringify([tenantQueryContext.generation, tenant, login,
    storage.getItem('fms_auth_source'), storage.getItem(CROSS_SESSION_STORAGE_KEY)])
}

const canView = computed(() => currentScope() !== null)
const canManage = computed(() => currentScope(true) !== null)
const filteredTemplates = computed(() => templates.value.filter(({ definition }) => matchesFilters(definition)))
const filteredPresets = computed(() => presets.value.filter(({ definition }) => matchesFilters(definition)))

function matchesFilters(definition: FormalVoucherDefinitionInput) {
  return (!filters.module || filters.module === definition.businessModule)
    && (!filters.type || filters.type === definition.businessType)
    && (!filters.keyword || `${definition.templateName} ${definition.voucherTypeCode}`.includes(filters.keyword))
}

function businessLabel(definition: FormalVoucherDefinitionInput) {
  return definition.businessModule ? `${definition.businessModule} / ${definition.businessType}` : '不限'
}

function adoptionStorageKey() {
  return `fms_formal_voucher_adoption:${JSON.stringify([storage.getItem('fms_tenant'), storage.getItem('fms_login_instance')])}`
}

function restoreAdoption() {
  const scope = currentScope()
  if (!scope || pending.value) return
  const storageKey = adoptionStorageKey()
  let payload = adoptionInDocument.get(storageKey)
  if (!payload) {
    try {
      const raw = window.sessionStorage.getItem(storageKey)
      const stored = raw ? JSON.parse(raw) as Partial<FormalVoucherAdoption> | null : null
      const decimal = (value: unknown): value is string => typeof value === 'string' && /^[1-9][0-9]{0,18}$/.test(value)
      if (stored) {
        const { requestKey, presetId, sourceVersionNo, expectedSourceRevision } = stored
        if (typeof requestKey === 'string' && /^[A-Za-z0-9._:-]{1,128}$/.test(requestKey)
          && decimal(presetId) && decimal(sourceVersionNo) && decimal(expectedSourceRevision)) {
          payload = { requestKey, presetId, sourceVersionNo, expectedSourceRevision }
        }
      }
    } catch { /* 浏览器存储不可用时，采用请求保留在当前文档。 */ }
  }
  if (payload) pending.value = { scope, storageKey, label: `预置 ${payload.presetId}`, payload }
}

function storeAdoption(key: string, payload: FormalVoucherAdoption | null) {
  if (payload) adoptionInDocument.set(key, payload)
  else adoptionInDocument.delete(key)
  try {
    if (payload) window.sessionStorage.setItem(key, JSON.stringify(payload))
    else window.sessionStorage.removeItem(key)
  } catch { /* 当前文档中的请求状态仍可使用。 */ }
}

async function refresh() {
  const scope = currentScope()
  if (!scope) return
  const sequence = ++loadSequence
  loading.value = true
  const [current, eligible] = await Promise.allSettled([listFormalVoucherTemplates(), listFormalVoucherPresets()])
  if (scope !== currentScope() || sequence !== loadSequence) return
  loading.value = false
  templates.value = current.status === 'fulfilled' ? current.value : []
  presets.value = eligible.status === 'fulfilled' ? eligible.value : []
  if (current.status === 'rejected') ElMessage.error(getApiErrorMessage(current.reason, '本企模板加载失败'))
  if (eligible.status === 'rejected') ElMessage.error(getApiErrorMessage(eligible.reason, '平台模板加载失败'))
}

function startAdoption(preset: FormalVoucherPresetOption) {
  const scope = currentScope(true)
  if (!scope || pending.value || loading.value || !presets.value.includes(preset)) return
  let requestKey: string
  try { requestKey = window.crypto.randomUUID() }
  catch { ElMessage.error('无法生成采用请求编号'); return }
  const payload = {
    requestKey, presetId: preset.presetId, sourceVersionNo: preset.sourceVersionNo,
    expectedSourceRevision: preset.sourceRevision
  }
  const storageKey = adoptionStorageKey()
  storeAdoption(storageKey, payload)
  pending.value = { scope, storageKey, label: preset.definition.templateName, payload }
  void submitAdoption()
}

async function submitAdoption() {
  const original = pending.value
  if (!original || original.scope !== currentScope(true) || adopting.value) return
  adopting.value = true
  try {
    const result = await adoptFormalVoucherPreset(original.payload)
    if (original.scope !== currentScope()) return
    storeAdoption(original.storageKey, null)
    pending.value = null
    ElMessage.success(`已采用平台模板，企业版号为 ${result.templateVersionNo}`)
    void refresh()
  } catch (error) {
    if (original.scope !== currentScope()) return
    const status = isAxiosError(error) ? error.response?.status : undefined
    if (status === 400 || status === 409) {
      storeAdoption(original.storageKey, null)
      pending.value = null
      if (status === 409) void refresh()
    }
    ElMessage.error(getApiErrorMessage(error, '未能确认采用结果，请重试原采用请求'))
  } finally {
    if (original.scope === currentScope()) adopting.value = false
  }
}

function openHistory(row: FormalVoucherTemplateView) {
  if (!currentScope() || !templates.value.includes(row)) return
  versionLoading.value = false
  historyRow.value = row
  versionQuery.value = row.templateVersionNo
  historyVisible.value = true
  void readVersion()
}

async function readVersion() {
  const scope = currentScope()
  const row = historyRow.value
  if (!scope || !row || versionLoading.value) return
  if (!/^[1-9][0-9]{0,18}$/.test(versionQuery.value)) {
    ElMessage.warning('请输入正整数版号')
    return
  }
  const sequence = ++versionSequence
  const isCurrent = () => scope === currentScope() && sequence === versionSequence
  version.value = null
  versionLoading.value = true
  try {
    const result = await getFormalVoucherTemplateVersion(row.templateId, versionQuery.value)
    if (isCurrent() && historyVisible.value) version.value = result
  } catch (error) {
    if (isCurrent() && historyVisible.value) ElMessage.error(getApiErrorMessage(error, '模板版本读取失败'))
  } finally {
    if (isCurrent()) versionLoading.value = false
  }
}

async function openEditor(row: FormalVoucherTemplateView) {
  const scope = currentScope(true)
  if (!scope || !templates.value.includes(row)) return
  const sequence = ++editorSequence
  const { templateName, voucherTypeCode, summaryText, businessModule, businessType } = row.definition
  editing.value = row
  Object.assign(editor, {
    name: templateName, voucherType: voucherTypeCode, summary: summaryText ?? '',
    module: businessModule ?? '', type: businessType ?? ''
  })
  voucherTypes.value = []
  editorVisible.value = true
  const tenant = storage.getItem('fms_tenant')
  if (!tenant || !hasStoredPermission('voucher:view')) return
  try {
    const types = await listVoucherTypes(tenant)
    if (scope !== currentScope(true) || sequence !== editorSequence || !editorVisible.value) return
    voucherTypes.value = types.filter((type) => type.enabled)
  } catch {
    if (scope === currentScope(true) && sequence === editorSequence && editorVisible.value) {
      ElMessage.warning('未能读取凭证类型列表，可直接填写编码')
    }
  }
}

async function save() {
  const scope = currentScope(true)
  const row = editing.value
  if (!scope || !row || !editorVisible.value || saving.value) return
  const { name, voucherType, summary, module, type } = editor
  if (!name || !voucherType || (module && !formalBusinesses.value[module]?.includes(type))) {
    ElMessage.warning('请填写模板名称、凭证类型及所选模块的适用业务')
    return
  }
  saving.value = true
  try {
    const result = await updateFormalVoucherTemplate(row.templateId, {
      expectedVersionNo: row.templateVersionNo,
      definition: {
        templateName: name, voucherTypeCode: voucherType, summaryText: summary.trim() ? summary : null,
        presentation: { layoutCode: 'STANDARD' }, businessModule: module || null, businessType: module ? type : null
      }
    })
    if (scope !== currentScope()) return
    editorVisible.value = false
    ElMessage.success(`模板已保存，当前为第 ${result.templateVersionNo} 版`)
    void refresh()
  } catch (error) {
    if (scope !== currentScope()) return
    if (isAxiosError(error) && error.response?.status === 409) {
      ElMessage.error(getApiErrorMessage(error, '模板版本已变化，请关闭编辑并重新查看当前模板'))
      void refresh()
    } else {
      ElMessage.error(getApiErrorMessage(error, '模板保存失败'))
    }
  } finally {
    if (scope === currentScope()) saving.value = false
  }
}

watch(() => [props.shortcutModule, props.shortcutType] as const, ([module, type]) => {
  filters.module = Object.hasOwn(formalBusinesses.value, module) ? module : ''
  filters.type = filters.module ? type : ''
}, { immediate: true })
watch(() => tenantQueryContext.generation, () => {
  templates.value = []
  presets.value = []
  loading.value = false
  pending.value = null
  adopting.value = false
  historyVisible.value = false
  historyRow.value = null
  version.value = null
  versionLoading.value = false
  editorVisible.value = false
  editing.value = null
  voucherTypes.value = []
  saving.value = false
  if (props.active) {
    restoreAdoption()
    void refresh()
  }
})
watch(() => props.active, (active) => {
  if (active) {
    restoreAdoption()
    void refresh()
  }
}, { immediate: true })
onBeforeUnmount(() => { alive = false })
</script>

<style scoped>
h3 { margin: 4px 0 0; font-size: 16px; }
.formal-filters { display: flex; flex-wrap: wrap; align-items: flex-end; }
.formal-filters :deep(.el-select) { width: 150px; }
.el-dialog .el-select { width: 100%; }
.el-alert .el-button { margin-left: 8px; }
</style>
