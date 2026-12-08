<template>
  <section v-if="canManage" class="page-stack">
    <div class="page-header">
      <h3>辅助核算规则模板</h3>
      <div class="header-actions">
        <el-button :loading="loading" :disabled="pending" @click="refreshTemplates">刷新</el-button>
        <el-button type="primary" :disabled="!ready || loading || pending" @click="openEditor()">新增模板</el-button>
      </div>
    </div>
    <el-alert v-if="readError" type="error" show-icon :closable="false" :title="readError" />
    <el-alert v-if="notice" :type="notice.type" show-icon :closable="false" :title="notice.message" />
    <el-table v-loading="loading" :data="templates" border row-key="templateId"
      :empty-text="ready ? '暂无辅助核算规则模板' : '尚未取得辅助核算规则模板'">
      <el-table-column prop="name" label="模板名称" min-width="150" />
      <el-table-column prop="templateCode" label="模板编码" min-width="170" />
      <el-table-column label="来源科目" min-width="220">
        <template #default="{ row }">
          {{ row.subjectRef.sourceYear }} 年 · {{ row.subjectRef.sourceVersionCode }} ·
          {{ row.subjectRef.scopeKind === 'CATEGORY' ? '类别' : '科目' }} {{ row.subjectRef.scopeRef }}
        </template>
      </el-table-column>
      <el-table-column label="辅助维度" min-width="160">
        <template #default="{ row }">{{ row.dimensions.map((item: AuxiliaryRuleTemplate['dimensions'][number]) => dimensionName(item.dimCode)).join('、') }}</template>
      </el-table-column>
      <el-table-column label="适用业务" min-width="110">
        <template #default="{ row }">{{ row.applicableBusinesses.join('、') }}</template>
      </el-table-column>
      <el-table-column prop="version" label="模板版本" min-width="100" />
      <el-table-column prop="versionNo" label="版号" width="80" />
      <el-table-column label="状态" width="80">
        <template #default="{ row }">{{ row.enabled ? '启用' : '停用' }}</template>
      </el-table-column>
      <el-table-column label="操作" width="190" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" :disabled="!ready || loading || pending" @click="openEditor(row)">编辑</el-button>
          <el-button link type="primary" :disabled="!ready || loading || pending" @click="changeEnabled(row)">
            {{ row.enabled ? '停用' : '启用' }}
          </el-button>
          <el-button link type="primary" :disabled="!ready || pending" @click="openHistory(row)">版本详情</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="historyVisible" title="模板版本详情" width="min(680px, 95vw)" @close="invalidateHistory">
      <el-form label-position="top" @submit.prevent="readHistory">
        <el-form-item label="版号" required>
          <el-input v-model="historyVersionNo" inputmode="numeric" maxlength="19" @input="invalidateHistory" />
        </el-form-item>
        <el-button native-type="submit" :loading="historyLoading">读取版本</el-button>
      </el-form>
      <el-alert v-if="historyError" type="error" show-icon :closable="false" :title="historyError" />
      <el-descriptions v-if="history" :column="1" border>
        <el-descriptions-item label="模板">{{ history.templateCode }} · {{ history.name }}</el-descriptions-item>
        <el-descriptions-item label="版本">
          第 {{ history.versionNo }} 版 · {{ history.version }} · 形成时修订 {{ history.versionRevision }}
        </el-descriptions-item>
        <el-descriptions-item label="当前状态">
          第 {{ history.currentVersionNo }} 版 · {{ history.enabled ? '启用' : '停用' }} · 修订 {{ history.revision }}
        </el-descriptions-item>
        <el-descriptions-item label="来源科目">
          {{ history.subjectRef.sourceYear }} 年 · {{ history.subjectRef.sourceVersionCode }} ·
          {{ history.subjectRef.scopeKind === 'CATEGORY' ? '类别' : '科目' }} {{ history.subjectRef.scopeRef }}
        </el-descriptions-item>
        <el-descriptions-item label="辅助维度">
          <div v-for="item in history.dimensions" :key="item.dimCode">
            {{ dimensionName(item.dimCode) }}（{{ item.dimCode }}，{{ item.required ? '必填' : '选填' }}，
            {{ item.multiValue ? '多值' : '单值' }}）
          </div>
        </el-descriptions-item>
        <el-descriptions-item label="适用业务">{{ history.applicableBusinesses.join('、') }}</el-descriptions-item>
        <el-descriptions-item label="说明">{{ history.description }}</el-descriptions-item>
      </el-descriptions>
    </el-dialog>

    <el-dialog v-model="editorVisible" :title="editing ? '编辑规则模板' : '新增规则模板'" width="min(680px, 95vw)"
      :close-on-click-modal="false" :close-on-press-escape="!pending" :show-close="!pending">
      <el-form label-position="top" :disabled="pending" @submit.prevent="saveTemplate">
        <el-alert v-if="formError" type="error" show-icon :closable="false" :title="formError" />
        <el-form-item label="模板名称" required><el-input v-model="form.name" /></el-form-item>
        <el-form-item label="来源年度" required>
          <el-input-number :model-value="form.sourceYear" :min="1" :max="9999" :precision="0" @update:model-value="changeYear" />
        </el-form-item>
        <el-form-item label="来源版本" required>
          <el-select v-if="canReadSubjects" :model-value="form.sourceVersionCode" :loading="loadingSources"
            :disabled="!form.sourceYear" filterable placeholder="选择已发布版本" no-data-text="暂无已发布的科目版本"
            @update:model-value="changeSourceVersion">
            <el-option v-for="version in sourceVersionChoices" :key="version" :label="version" :value="version" />
          </el-select>
          <el-input v-else :model-value="form.sourceVersionCode" @update:model-value="changeSourceVersion" />
        </el-form-item>
        <el-form-item label="科目范围" required>
          <el-radio-group :model-value="form.scopeKind" @update:model-value="changeScopeKind">
            <el-radio value="SUBJECT">单一科目</el-radio>
            <el-radio value="CATEGORY">科目类别</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item :label="form.scopeKind === 'CATEGORY' ? '科目类别' : '科目编码'" required>
          <el-select v-if="canReadSubjects" v-model="form.scopeRef" :loading="loadingSources"
            :disabled="!form.sourceVersionCode || !form.scopeKind" filterable placeholder="选择科目范围"
            no-data-text="暂无可选科目范围">
            <el-option v-for="option in sourceScopeChoices" :key="option.value" :label="option.label" :value="option.value" />
          </el-select>
          <el-select v-else-if="form.scopeKind === 'CATEGORY'" v-model="form.scopeRef" placeholder="选择科目类别">
            <el-option v-for="category in categories" :key="category" :label="category" :value="category" />
          </el-select>
          <el-input v-else v-model="form.scopeRef" :disabled="!form.scopeKind" />
        </el-form-item>
        <el-alert v-if="sourceError" type="warning" show-icon :closable="false" :title="sourceError">
          <el-button link type="primary" :disabled="pending || loadingSources" @click="refreshSources">重读科目来源</el-button>
        </el-alert>
        <el-form-item label="辅助维度" required>
          <div v-if="bankDeposit">
            <p>银行存款使用项目和一项自定义维度，两项均为选填单值。更换自定义维度后，保存会生成新版。</p>
            <el-select :model-value="bankCustomDimension" aria-label="银行存款自定义维度"
              placeholder="选择一个自定义维度" @change="selectBankCustomDimension">
              <el-option v-for="option in bankCustomOptions" :key="option.code" :value="option.code" :label="option.name" />
            </el-select>
          </div>
          <el-checkbox-group v-else :model-value="form.dimensions.map(item => item.dimCode)" @update:model-value="selectDimensions">
            <el-checkbox v-for="option in dimensionOptions" :key="option.code" :value="option.code">{{ option.name }}</el-checkbox>
          </el-checkbox-group>
          <div v-if="!bankDeposit && form.dimensions.length" class="dimension-settings">
            <div v-for="item in form.dimensions" :key="item.dimCode" class="dimension-setting">
              <span>{{ dimensionName(item.dimCode) }}</span>
              <el-checkbox v-model="item.required">必填</el-checkbox>
              <el-checkbox v-model="item.multiValue">允许多值</el-checkbox>
            </div>
          </div>
        </el-form-item>
        <el-form-item label="适用业务" required>
          <el-checkbox-group v-model="form.applicableBusinesses">
            <el-checkbox value="期初">期初</el-checkbox>
            <el-checkbox value="凭证">凭证</el-checkbox>
          </el-checkbox-group>
        </el-form-item>
        <el-form-item label="模板版本" required><el-input v-model="form.version" /></el-form-item>
        <el-form-item label="状态" required>
          <el-radio-group v-model="form.enabled">
            <el-radio :value="true">启用</el-radio>
            <el-radio :value="false">停用</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="说明"><el-input v-model="form.description" type="textarea" :rows="2" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="pending" @click="editorVisible = false">取消</el-button>
        <el-button type="primary" :loading="pending" :disabled="!ready || loadingSources" @click="saveTemplate">保存</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { isAxiosError } from 'axios'
import { ElMessageBox } from 'element-plus'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import {
  createPlatformAuxiliaryRuleTemplate,
  getApiErrorMessage,
  getPlatformAuxiliaryRuleTemplateVersion,
  getSystemPresetSubjectTree,
  listPlatformAuxiliaryRuleTemplates,
  listSystemPresetSubjectVersions,
  updatePlatformAuxiliaryRuleTemplate,
  type AccountingSubject,
  type AuxiliaryRuleTemplate,
  type PlatformAuxiliaryRuleTemplateDraft,
  type PlatformAuxiliaryRuleTemplateVersion
} from '../api/p1'
import { CROSS_SESSION_STORAGE_KEY } from '../utils/cross-tenant-session'
import { hasStoredPermission } from '../utils/stored-permission'
import { tenantQueryContext } from '../utils/tenant-query-context'

type SubjectRef = AuxiliaryRuleTemplate['subjectRef']
type TemplateForm = Omit<PlatformAuxiliaryRuleTemplateDraft, 'subjectRef' | 'enabled'>
  & Partial<Pick<SubjectRef, 'sourceYear' | 'scopeKind'>>
  & Pick<SubjectRef, 'sourceVersionCode' | 'scopeRef'>
  & { enabled?: boolean }

const dimensionOptions = [
  { code: 'BRAND', name: '品牌' }, { code: 'DEPARTMENT', name: '部门' }, { code: 'EMPLOYEE', name: '员工' },
  { code: 'SUPPLIER', name: '供应商' }, { code: 'CUSTOMER', name: '客户' }, { code: 'REGION', name: '区域' },
  { code: 'PROJECT', name: '项目' }, { code: 'CUSTOM1', name: '自定义维度一' }, { code: 'CUSTOM2', name: '自定义维度二' },
  { code: 'CUSTOM3', name: '自定义维度三' }
]
const bankCustomOptions = dimensionOptions.filter(option => ['CUSTOM1', 'CUSTOM2', 'CUSTOM3'].includes(option.code))
const categories = ['资产', '负债', '共同', '权益', '成本', '损益']
function dimensionName(code: string) {
  return dimensionOptions.find(option => option.code === code)?.name ?? code
}

function platformSession() {
  return window.localStorage.getItem('fms_tenant') === 'system'
    && !window.localStorage.getItem(CROSS_SESSION_STORAGE_KEY)
    && hasStoredPermission('auxiliary_rule_template:manage')
    ? window.localStorage.getItem('fms_login_instance') : null
}

const canManage = computed(() => {
  void tenantQueryContext.generation
  return !tenantQueryContext.changing && Boolean(platformSession())
})
const canReadSubjects = computed(() => {
  void tenantQueryContext.generation
  return canManage.value && hasStoredPermission('subject:version_view')
})
const templates = ref<AuxiliaryRuleTemplate[]>([])
const pending = ref(false)
const loading = ref(false)
const ready = ref(false)
const readError = ref('')
const notice = ref<{ type: 'success' | 'warning' | 'error'; message: string }>()
const editorVisible = ref(false)
const editing = ref<AuxiliaryRuleTemplate>()
const form = ref<TemplateForm>(blankForm())
const bankDeposit = computed(() => form.value.scopeKind === 'SUBJECT' && form.value.scopeRef.trim() === '1002')
const bankCustomDimension = computed(() => selectedBankCustomDimension(form.value.dimensions))
const formError = ref('')
const loadingSources = ref(false)
const sourceError = ref('')
const publishedVersions = ref<string[]>([])
const sourceSubjects = ref<AccountingSubject[]>([])
const verifiedSource = ref<{ year: number; version: string }>()
const historyVisible = ref(false)
const historyTemplateId = ref('')
const historyVersionNo = ref('')
const historyError = ref('')
const historyLoading = ref(false)
const history = ref<PlatformAuxiliaryRuleTemplateVersion>()
let active = true
let listRequest = 0
let sourceRequest = 0
let historyRequest = 0

function blankForm(): TemplateForm {
  return { name: '', version: '', description: '', sourceVersionCode: '', scopeRef: '', dimensions: [], applicableBusinesses: [] }
}

function currentSession() {
  const generation = tenantQueryContext.generation
  const instance = platformSession()
  return () => active && Boolean(instance) && platformSession() === instance
    && tenantQueryContext.generation === generation && !tenantQueryContext.changing
}

function invalidateHistory() {
  ++historyRequest
  history.value = undefined
  historyError.value = ''
  historyLoading.value = false
}

function openHistory(row: AuxiliaryRuleTemplate) {
  historyTemplateId.value = row.templateId
  historyVersionNo.value = row.versionNo
  historyVisible.value = true
  void readHistory()
}

async function readHistory() {
  invalidateHistory()
  if (!canManage.value || !historyVisible.value || !historyTemplateId.value) return
  const versionNo = historyVersionNo.value
  if (!/^[1-9][0-9]{0,18}$/.test(versionNo)) {
    historyError.value = '请输入正整数版号。'
    return
  }
  const templateId = historyTemplateId.value
  const request = historyRequest
  const sameSession = currentSession()
  // 对话框或会话切换后丢弃旧响应，历史详情按实际请求的模板和版本显示。
  const current = () => sameSession() && historyVisible.value && request === historyRequest
    && templateId === historyTemplateId.value && versionNo === historyVersionNo.value
  historyLoading.value = true
  try {
    const result = await getPlatformAuxiliaryRuleTemplateVersion(templateId, versionNo)
    if (current()) {
      if (result.templateId !== templateId || result.versionNo !== versionNo) {
        historyError.value = '返回的模板或版本与本次查询不一致。'
      } else {
        history.value = result
      }
    }
  } catch (error) {
    if (current()) historyError.value = getApiErrorMessage(error, '模板版本读取失败。')
  } finally {
    if (current()) historyLoading.value = false
  }
}

const sourceVersionChoices = computed(() => {
  const prior = editing.value?.subjectRef
  return prior && prior.sourceYear === form.value.sourceYear && !publishedVersions.value.includes(prior.sourceVersionCode)
    ? [...publishedVersions.value, prior.sourceVersionCode] : publishedVersions.value
})
const knownScopeChoices = computed(() => form.value.scopeKind === 'CATEGORY'
  ? [...new Set(sourceSubjects.value.map(subject => subject.category))].map(value => ({ value, label: value }))
  : sourceSubjects.value.map(subject => ({ value: subject.subjectCode, label: `${subject.subjectCode} ${subject.subjectName}` })))
const sourceScopeChoices = computed(() => {
  const prior = editing.value?.subjectRef
  return prior && prior.sourceYear === form.value.sourceYear && prior.sourceVersionCode === form.value.sourceVersionCode
    && prior.scopeKind === form.value.scopeKind && !knownScopeChoices.value.some(option => option.value === prior.scopeRef)
    ? [...knownScopeChoices.value, { value: prior.scopeRef, label: prior.scopeRef }] : knownScopeChoices.value
})

async function refreshTemplates() {
  if (!canManage.value) return
  const isCurrent = currentSession()
  const request = ++listRequest
  loading.value = true
  ready.value = false
  readError.value = ''
  try {
    const rows = await listPlatformAuxiliaryRuleTemplates()
    if (isCurrent() && request === listRequest) {
      templates.value = rows
      ready.value = true
    }
  } catch (error) {
    if (isCurrent() && request === listRequest) {
      readError.value = getApiErrorMessage(error, '辅助核算规则模板暂不可读取。')
    }
  } finally {
    if (isCurrent() && request === listRequest) loading.value = false
  }
}

function openEditor(row?: AuxiliaryRuleTemplate) {
  editing.value = row
  form.value = row ? {
    name: row.name, ...row.subjectRef, dimensions: row.dimensions.map(item => ({ ...item })),
    applicableBusinesses: [...row.applicableBusinesses], version: row.version, enabled: row.enabled, description: row.description
  } : blankForm()
  formError.value = ''
  editorVisible.value = true
}

function changeYear(year: number | null | undefined) {
  if (year === form.value.sourceYear) return
  form.value.sourceYear = year ?? undefined
  changeSourceVersion('')
}

function changeSourceVersion(version: string) {
  if (version === form.value.sourceVersionCode) return
  form.value.sourceVersionCode = version
  form.value.scopeRef = ''
}

function changeScopeKind(kind: string | number | boolean | undefined) {
  if (kind !== 'SUBJECT' && kind !== 'CATEGORY') return
  if (kind === form.value.scopeKind) return
  form.value.scopeKind = kind
  form.value.scopeRef = ''
}

function selectDimensions(values: Array<string | number | boolean>) {
  form.value.dimensions = values.map(dimCode => form.value.dimensions.find(item => item.dimCode === dimCode)
    ?? { dimCode: String(dimCode), required: false, multiValue: false })
}

function selectedBankCustomDimension(dimensions: TemplateForm['dimensions']) {
  if (dimensions.length !== 2 || dimensions.some(item => item.required || item.multiValue)
    || !dimensions.some(item => item.dimCode === 'PROJECT')) return undefined
  return dimensions.find(item => bankCustomOptions.some(option => option.code === item.dimCode))?.dimCode
}

function selectBankCustomDimension(code: string) {
  if (bankCustomOptions.some(option => option.code === code)) {
    form.value.dimensions = ['PROJECT', code].map(dimCode => ({ dimCode, required: false, multiValue: false }))
  }
}

async function refreshSources() {
  const request = ++sourceRequest
  const isCurrent = currentSession()
  const year = form.value.sourceYear
  const version = form.value.sourceVersionCode
  const current = () => request === sourceRequest && isCurrent() && editorVisible.value && canReadSubjects.value
    && form.value.sourceYear === year && form.value.sourceVersionCode === version
  publishedVersions.value = []
  sourceSubjects.value = []
  sourceError.value = ''
  verifiedSource.value = undefined
  loadingSources.value = false
  if (!editorVisible.value || !canReadSubjects.value || year === undefined || !Number.isInteger(year) || year < 1 || year > 9999) return
  loadingSources.value = true
  try {
    const versions = await listSystemPresetSubjectVersions(year)
    if (!current()) return
    publishedVersions.value = versions.filter(row => row.tenantCode === 'SYSTEM' && row.year === year
      && row.status === '已发布').map(row => row.versionCode)
    if (!version || !publishedVersions.value.includes(version)) return
    const tree = await getSystemPresetSubjectTree(year, version)
    if (!current()) return
    if (tree.tenantCode !== 'SYSTEM' || tree.year !== year || tree.versionCode !== version) {
      sourceError.value = '已读取的科目版本与所选来源不一致。'
      return
    }
    sourceSubjects.value = tree.subjects
    verifiedSource.value = { year, version }
  } catch (error) {
    if (current()) sourceError.value = getApiErrorMessage(error, '暂不可读取已发布的科目来源。')
  } finally {
    if (current()) loadingSources.value = false
  }
}

function sameSource(left: SubjectRef, right: SubjectRef) {
  return left.sourceYear === right.sourceYear && left.sourceVersionCode === right.sourceVersionCode
    && left.scopeKind === right.scopeKind && left.scopeRef === right.scopeRef
}

function readDraft(): PlatformAuxiliaryRuleTemplateDraft | undefined {
  const { name, sourceYear, sourceVersionCode, scopeKind, scopeRef, dimensions, applicableBusinesses, version, enabled, description } = form.value
  if (!name.trim() || [...name].length > 128) {
    formError.value = '请输入不超过 128 个字符的模板名称。'
    return
  }
  if (sourceYear === undefined || !Number.isInteger(sourceYear) || sourceYear < 1 || sourceYear > 9999
    || !sourceVersionCode.trim() || !scopeKind || !scopeRef.trim()) {
    formError.value = '请完整填写来源年度、已发布版本及科目范围。'
    return
  }
  if (!version.trim() || enabled === undefined || !dimensions.length || !applicableBusinesses.length) {
    formError.value = '请输入模板版本，并选择状态、辅助维度和适用业务。'
    return
  }
  if (bankDeposit.value && (!editing.value || enabled) && !bankCustomDimension.value) {
    formError.value = '请选择银行存款模板使用的自定义维度。'
    return
  }
  const subjectRef = { sourceYear, sourceVersionCode, scopeKind, scopeRef }
  const prior = editing.value?.subjectRef
  const sourceChanged = !prior || !sameSource(prior, subjectRef)
  if (canReadSubjects.value && (sourceChanged || enabled)
    && (verifiedSource.value?.year !== sourceYear || verifiedSource.value.version !== sourceVersionCode
      || !knownScopeChoices.value.some(option => option.value === scopeRef))) {
    formError.value = '请从已发布的科目版本选择有效来源。'
    return
  }
  return {
    name, subjectRef, dimensions: dimensions.map(item => ({ ...item })),
    applicableBusinesses: [...applicableBusinesses], version, enabled, description
  }
}

function changesBetween(row: AuxiliaryRuleTemplate, draft: PlatformAuxiliaryRuleTemplateDraft) {
  const changes: Partial<PlatformAuxiliaryRuleTemplateDraft> = {}
  if (row.name !== draft.name) changes.name = draft.name
  if (row.version !== draft.version) changes.version = draft.version
  if (row.description !== draft.description) changes.description = draft.description
  if (row.enabled !== draft.enabled) changes.enabled = draft.enabled
  if (!sameSource(row.subjectRef, draft.subjectRef)) changes.subjectRef = draft.subjectRef
  if (row.dimensions.length !== draft.dimensions.length || !row.dimensions.every((saved, index) => {
    const current = draft.dimensions[index]
    return current && saved.dimCode === current.dimCode && saved.required === current.required && saved.multiValue === current.multiValue
  })) changes.dimensions = draft.dimensions
  if (row.applicableBusinesses.length !== draft.applicableBusinesses.length
    || !row.applicableBusinesses.every((business, index) => business === draft.applicableBusinesses[index])) {
    changes.applicableBusinesses = draft.applicableBusinesses
  }
  return changes
}

async function confirmEnabledChange(row: AuxiliaryRuleTemplate, enabled: boolean) {
  const action = enabled ? '启用' : '停用'
  const impact = enabled ? '符合条件的企业可继续引用该模板。' : '企业将无法新引用该模板。可以重新启用。'
  try {
    await ElMessageBox.confirm(`确认${action}“${row.name}”？${impact} 已应用到企业的规则保留原定义。`, `${action}模板`, {
      confirmButtonText: `确认${action}`, cancelButtonText: '取消', type: 'warning'
    })
    return true
  } catch {
    return false
  }
}

async function saveTemplate() {
  if (!canManage.value || !ready.value || pending.value || loadingSources.value) return
  formError.value = ''
  const draft = readDraft()
  if (!draft) return
  const row = editing.value
  const changes = row ? changesBetween(row, draft) : null
  if (changes && !Object.keys(changes).length) {
    editorVisible.value = false
    return
  }
  await runMutation(row && row.enabled !== draft.enabled ? () => confirmEnabledChange(row, draft.enabled) : undefined,
    () => row && changes
      ? updatePlatformAuxiliaryRuleTemplate(row.templateId, { expectedRevision: row.revision, ...changes })
      : createPlatformAuxiliaryRuleTemplate(draft), row ? '模板已更新。' : '模板已新增。')
}

async function changeEnabled(row: AuxiliaryRuleTemplate) {
  const enabled = !row.enabled
  await runMutation(() => confirmEnabledChange(row, enabled),
    () => updatePlatformAuxiliaryRuleTemplate(row.templateId, { expectedRevision: row.revision, enabled }),
    enabled ? '模板已启用。' : '模板已停用。')
}

async function runMutation(confirm: (() => Promise<boolean>) | undefined, submit: () => Promise<AuxiliaryRuleTemplate>, success: string) {
  if (!canManage.value || !ready.value || pending.value || loading.value) return
  const isCurrent = currentSession()
  pending.value = true
  notice.value = undefined
  try {
    if (confirm && !await confirm()) return
    if (!isCurrent()) return
    const saved = await submit()
    if (!isCurrent()) return
    const prior = templates.value.findIndex(row => row.templateId === saved.templateId)
    if (prior < 0) templates.value = [...templates.value, saved]
    else templates.value.splice(prior, 1, saved)
    editorVisible.value = false
    notice.value = { type: 'success', message: success }
    await refreshTemplates()
  } catch (error) {
    if (!isCurrent()) return
    const status = isAxiosError(error) ? error.response?.status : undefined
    if (status === 409 || status === undefined || status >= 500) {
      editorVisible.value = false
      notice.value = { type: 'warning', message: status === 409
        ? '模板已变化。请核对刷新后的模板列表，再编辑最新版本。'
        : '保存结果待确认。请核对刷新后的模板列表，再决定是否继续。' }
      await refreshTemplates()
    } else {
      const message = getApiErrorMessage(error, '辅助核算规则模板保存失败。')
      if (editorVisible.value) formError.value = message
      else notice.value = { type: 'error', message }
    }
  } finally {
    if (isCurrent()) pending.value = false
  }
}

watch([() => tenantQueryContext.generation, canManage], () => {
  listRequest++
  sourceRequest++
  templates.value = []
  editorVisible.value = false
  historyVisible.value = false
  historyTemplateId.value = ''
  invalidateHistory()
  editing.value = undefined
  form.value = blankForm()
  pending.value = false
  loading.value = false
  ready.value = false
  readError.value = ''
  notice.value = undefined
  if (canManage.value) void refreshTemplates()
}, { immediate: true })
watch([editorVisible, canReadSubjects, () => form.value.sourceYear, () => form.value.sourceVersionCode], () => {
  void refreshSources()
})
onBeforeUnmount(() => { active = false })
</script>

<style scoped>
.dimension-settings { width: 100%; }
.dimension-setting { display: grid; grid-template-columns: 9em max-content max-content; gap: 8px; align-items: center; }
</style>
