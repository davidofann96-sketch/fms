<template>
  <el-card v-if="scope" shadow="never" aria-labelledby="migration-supplement-heading">
    <template #header>
      <div class="supplement-heading">
        <h3 id="migration-supplement-heading">余额迁移用途累计</h3>
        <el-button v-if="canManage && pendingSave" @click="editorVisible = true">处理待核保存</el-button>
        <el-button v-else-if="canEdit && page" type="primary" @click="openEditor()">新增累计</el-button>
      </div>
    </template>

    <el-form class="filter-bar" inline @submit.prevent>
      <el-form-item label="用途" for="migration-purpose">
        <el-select id="migration-purpose" v-model="purpose" class="purpose-filter" clearable placeholder="全部用途"
          @change="load()">
          <el-option v-for="option in purposes" :key="option.value" :value="option.value" :label="option.label" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button :disabled="loading" @click="load()">刷新</el-button>
      </el-form-item>
    </el-form>

    <div v-if="page" class="coverage-row" aria-label="当前可见范围的用途覆盖状态">
      <el-tag v-for="option in purposes" :key="option.value" effect="plain" type="info">
        {{ option.label }} · {{ coverageLabel(page.coverage[option.value]) }}
      </el-tag>
    </div>

    <el-alert v-if="loadError" :title="loadError" type="error" show-icon :closable="false" />
    <el-alert v-if="canManage && recoveredResult" class="recovered-result" title="已核实原提交"
      :description="recoveredResult" type="success" show-icon @close="recoveredResult = ''" />
    <el-table v-loading="loading" :data="page?.items ?? []" row-key="supplementId" border
      :empty-text="loading ? '正在读取' : loadError ? '未取得累计明细' : '当前范围暂无累计明细'">
      <el-table-column label="用途" min-width="112">
        <template #default="{ row }">{{ purposeLabel(row.purpose) }}</template>
      </el-table-column>
      <el-table-column prop="metricCode" label="指标编码" min-width="136" />
      <el-table-column prop="businessYear" label="业务年度" width="96" />
      <el-table-column label="累计区间" min-width="222">
        <template #default="{ row }">{{ row.rangeStart }} 至 {{ row.rangeEnd }}</template>
      </el-table-column>
      <el-table-column label="方向" width="84">
        <template #default="{ row }">{{ directionLabel(row.direction) }}</template>
      </el-table-column>
      <el-table-column label="本位币金额" min-width="148" align="right">
        <template #default="{ row }">{{ amountLabel(row.functionalAmount, row.functionalCurrency) }}</template>
      </el-table-column>
      <el-table-column label="原币金额" min-width="148" align="right">
        <template #default="{ row }">{{ originalAmountLabel(row) }}</template>
      </el-table-column>
      <el-table-column label="原系统来源" min-width="190" show-overflow-tooltip>
        <template #default="{ row }">{{ sourceLabel(row) }}</template>
      </el-table-column>
      <el-table-column v-if="canEdit" label="操作" width="88" fixed="right">
        <template #default="{ row }">
          <el-button v-if="row.basis?.evidence.kind === 'RECONCILED_ORIGINAL_ROW'" size="small"
            :disabled="!!pendingSave" @click="openEditor(row)">
            编辑
          </el-button>
        </template>
      </el-table-column>
    </el-table>

    <div v-if="page?.nextCursor || cursor" class="button-row supplement-pagination" aria-label="累计明细分页">
      <el-button v-if="cursor" :disabled="loading" @click="load()">返回首页</el-button>
      <el-button v-if="page?.nextCursor" :disabled="loading" @click="load(page?.nextCursor ?? undefined)">下一页</el-button>
    </div>

    <el-dialog v-if="canManage && editor && (canEdit || pendingSave)" v-model="editorVisible"
      :title="editor.supplementId ? '编辑迁移累计' : '新增迁移累计'"
      width="min(760px, 95vw)" :show-close="!mutationBusy" :close-on-click-modal="false"
      :close-on-press-escape="!mutationBusy" @closed="closeEditor()">
      <el-form label-width="132px" :disabled="mutationBusy || !!pendingSave" @submit.prevent>
        <el-form-item label="用途" required>
          <el-select v-model="editor.purpose" placeholder="请选择用途" :disabled="!!editor.supplementId">
            <el-option v-for="option in purposes" :key="option.value" :value="option.value" :label="option.label" />
          </el-select>
        </el-form-item>
        <el-form-item label="业务年度" required>
          <el-input v-model="editor.businessYear" inputmode="numeric" maxlength="4" />
        </el-form-item>
        <el-form-item v-for="field in sourceFields" :key="field.value" :label="field.label" required>
          <el-input v-model="editor[field.value]" />
        </el-form-item>
        <el-form-item v-if="editor.purpose && editor.purpose !== 'CASH_FLOW'" label="本企科目" required>
          <el-select v-model="editor.subjectId" filterable placeholder="请选择启用末级科目">
            <el-option v-for="subject in selectableSubjects" :key="subject.stableSubjectId"
              :label="`${subject.subjectCode} ${subject.subjectName}`" :value="subject.stableSubjectId" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="editor.purpose && editor.purpose !== 'CASH_FLOW' && dimensionTypes.length" label="辅助组合">
          <div class="supplement-fields">
            <el-select v-for="dimension in dimensionTypes" :key="dimension.dimCode" clearable filterable
              v-model="editor.combination[dimension.dimCode]" :aria-label="dimension.displayName || dimension.dimName"
              :placeholder="dimension.displayName || dimension.dimName">
              <el-option v-for="value in valuesFor(dimension.dimCode)" :key="value.valueId || value.id"
                :label="`${value.valueCode} ${value.valueName}`" :value="value.valueId || value.id" />
            </el-select>
          </div>
        </el-form-item>
        <el-form-item label="原币情况" required>
          <el-select v-model="editor.currencyStatus" placeholder="请选择原币情况">
            <el-option label="原系统提供" value="PROVIDED" />
            <el-option label="原系统未提供" value="NOT_PROVIDED" />
            <el-option label="不适用原币" value="NOT_APPLICABLE" />
          </el-select>
        </el-form-item>
        <el-form-item label="原始累计记录" required>
          <el-input v-model="editor.originalText" type="textarea" :rows="4" spellcheck="false"
            placeholder="从原件复制表头及对应的一行累计记录，列之间用制表符分隔。" />
        </el-form-item>
        <el-form-item v-if="originalRow" label="核对原记录列" required>
          <div class="supplement-fields">
            <label v-for="field in activeColumns" :key="field.value">
              {{ field.label }}{{ field.required ? '' : '（如原行提供）' }}
              <el-select v-model="editor.columns[field.value]" :aria-label="field.label" :clearable="!field.required" placeholder="请选择原列">
                <el-option v-for="header in originalRow.headers" :key="header" :label="header" :value="header" />
              </el-select>
            </label>
          </div>
          <p v-if="requiresNegativeEvidence" class="evidence-help">
            区间组成列应来自原始累计记录，格式如 <code>[["原单据标识","原记录行标识"]]</code>。
          </p>
        </el-form-item>
        <el-form-item v-if="editor.purpose === 'LEDGER_YTD'" label="报表期初推导">
          <el-checkbox v-model="editor.includeOpeningEvidence">提交转入余额与本年累计的对账原件</el-checkbox>
        </el-form-item>
        <p v-if="requiresNegativeEvidence" class="evidence-help">
          负净额须提供区间组成涉及的原件，以及红字、冲回或更正明确指向的原单。系统按原行核对关系与金额。
        </p>
        <fieldset v-for="proof in evidenceForms" :key="proof.row.id" class="evidence-form">
          <legend>{{ proof.label }}</legend>
          <el-form-item label="原件记录" required>
            <el-input v-model="proof.row.originalText" type="textarea" :rows="3" spellcheck="false"
              placeholder="从原件复制表头及对应的一行记录，列之间用制表符分隔。" />
          </el-form-item>
          <el-form-item v-if="proof.parsed" label="核对原件列" required>
            <div class="supplement-fields">
              <label v-for="field in proof.fields" :key="field.value">
                {{ field.label }}{{ field.required === false ? '（如原行提供）' : '' }}
                <el-select v-model="proof.row.columns[field.value]" :aria-label="field.label"
                  :clearable="field.required === false" placeholder="请选择原列">
                  <el-option v-for="header in proof.parsed.headers" :key="header" :label="header" :value="header" />
                </el-select>
              </label>
            </div>
          </el-form-item>
          <el-form-item v-if="proof.kind === 'negative' && editor.negativeRows.length > 2">
            <el-button @click="removeNegativeRow(proof.row.id)">移除此记录</el-button>
          </el-form-item>
        </fieldset>
        <el-form-item v-if="requiresNegativeEvidence">
          <el-button @click="addNegativeRow()">添加原件记录</el-button>
        </el-form-item>
      </el-form>
      <el-alert v-if="mutationError" :title="mutationError" type="warning" show-icon :closable="false" />
      <p v-if="pendingSave" class="operation-key">操作号 <code>{{ pendingSave.operationId }}</code></p>
      <template #footer>
        <template v-if="pendingSave">
          <el-button :loading="mutationBusy" @click="pendingSave && runSave(pendingSave, true)">查询原提交</el-button>
          <el-button :disabled="mutationBusy || !canEdit" @click="pendingSave && runSave(pendingSave)">重试原提交</el-button>
        </template>
        <template v-else>
          <el-button :disabled="mutationBusy" @click="editorVisible = false">取消</el-button>
          <el-button type="primary" :loading="mutationBusy" @click="submit()">保存</el-button>
        </template>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { isAxiosError } from 'axios'
import { ElMessage } from 'element-plus'
import {
  getApiErrorMessage,
  getMigrationSupplementOperation,
  listMigrationSupplements,
  saveMigrationSupplement,
  type AccountingSubject,
  type AuxiliaryType,
  type AuxiliaryValue,
  type MigrationSupplementColumn,
  type MigrationSupplementEvidenceColumn,
  type MigrationSupplementEvidenceRow,
  type MigrationSupplementItem,
  type MigrationSupplementOriginalCurrencyStatus,
  type MigrationSupplementPage,
  type MigrationSupplementPurpose,
  type MigrationSupplementSaveRequest
} from '../api/p1'
import { isCrossTenantSession } from '../utils/cross-tenant-session'
import { formatLedgerAmount } from '../utils/ledger-print'
import { hasStoredPermission } from '../utils/stored-permission'
import { tenantQueryContext } from '../utils/tenant-query-context'

const props = defineProps<{
  tenant: string
  exactAmounts: boolean
  sealed: boolean
  subjects: AccountingSubject[]
  dimensionTypes: AuxiliaryType[]
  dimensionValues: Record<string, AuxiliaryValue[]>
}>()

const purposes: ReadonlyArray<{ value: MigrationSupplementPurpose; label: string }> = [
  { value: 'LEDGER_YTD', label: '账簿本年累计' },
  { value: 'REPORT_OPENING', label: '报表期初' },
  { value: 'NORMAL_PROFIT', label: '正常损益' },
  { value: 'CASH_FLOW', label: '建账前现金流' },
  { value: 'COMPARATIVE', label: '比较数据' }
]

const purpose = ref<MigrationSupplementPurpose | ''>('')
const cursor = ref<string>()
const page = shallowRef<MigrationSupplementPage>()
const loading = ref(false)
const loadError = ref('')
let request: AbortController | undefined

const sourceFields = [
  { value: 'sourceNamespace', label: '原系统标识' },
  { value: 'sourceLedgerKey', label: '原账套标识' },
  { value: 'sourceObjectKey', label: '原件标识' },
  { value: 'sourceLineKey', label: '原记录行标识' }
] as const

type EvidenceDraft = MigrationSupplementEvidenceRow & { id: number }

type Editor = {
  supplementId: string | null
  migrationId: string | null
  revision: string | null
  purpose: MigrationSupplementPurpose | ''
  businessYear: string
  subjectId: string
  sourceNamespace: string
  sourceLedgerKey: string
  sourceObjectKey: string
  sourceLineKey: string
  combination: Record<string, string>
  currencyStatus: MigrationSupplementOriginalCurrencyStatus | ''
  originalText: string
  columns: Partial<Record<MigrationSupplementColumn, string>>
  negativeRows: EvidenceDraft[]
  includeOpeningEvidence: boolean
  transferRow: EvidenceDraft
  annualRow: EvidenceDraft
}

const editor = ref<Editor>()
const editorVisible = ref(false)
const mutationBusy = ref(false)
const mutationError = ref('')
const pendingSave = shallowRef<MigrationSupplementSaveRequest>()
const recoveredResult = ref('')
let nextEvidenceRowId = 0

const selectableSubjects = computed(() => props.subjects.filter((subject): subject is AccountingSubject & { stableSubjectId: string } =>
  subject.tenantCode === props.tenant && subject.enabled && subject.leaf && !!subject.stableSubjectId && !!subject.versionCode
))

function parseOriginalRow(text: string) {
  const rows = text.replace(/(?:\r\n|\r|\n)$/, '').split(/\r\n|\r|\n/)
  if (rows.length !== 2) return undefined
  const headers = rows[0].split('\t')
  const values = rows[1].split('\t')
  if (headers.length !== values.length || headers.some(header => !header.trim()) || new Set(headers).size !== headers.length) {
    return undefined
  }
  return { headers, values }
}

const originalRow = computed(() => parseOriginalRow(editor.value?.originalText ?? ''))

function originalCell(column: MigrationSupplementColumn, columns = editor.value?.columns) {
  const row = originalRow.value
  const header = columns?.[column]
  return row && header ? row.values[row.headers.indexOf(header)] ?? '' : ''
}

const requiresNegativeEvidence = computed(() => {
  const purpose = editor.value?.purpose
  // 只对来源规则适用的负净额收集更正依据。金额保持十进制文本，负零按零处理。
  return (purpose === 'LEDGER_YTD' || purpose === 'CASH_FLOW')
    && (negativeAmount(sourceAmount(originalCell('functionalAmount')) ?? '')
      || negativeAmount(sourceAmount(originalCell('originalAmount')) ?? ''))
})

const activeColumns = computed(() => {
  const form = editor.value
  const fromYear = originalCell('rangeStart').slice(0, 4)
  const toYear = originalCell('rangeEnd').slice(0, 4)
  const yearRequired = !!(form?.businessYear && fromYear && toYear)
    && (Number(form?.businessYear) !== Number(fromYear) || Number(fromYear) !== Number(toYear))
  const currencyRequired = form?.currencyStatus === 'PROVIDED'
  const fields: { value: MigrationSupplementColumn; label: string; required: boolean }[] = [
    { value: 'purpose', label: '用途', required: true },
    { value: 'metricCode', label: '指标', required: true },
    { value: 'rangeStart', label: '起始日', required: true },
    { value: 'rangeEnd', label: '截止日', required: true },
    { value: 'businessYear', label: '所属年度', required: yearRequired },
    { value: 'direction', label: '方向', required: true },
    { value: 'functionalCurrency', label: '本位币', required: true },
    { value: 'functionalAmount', label: '本位币金额', required: true },
    { value: 'objectCode', label: form?.purpose === 'CASH_FLOW' ? '现金流项目' : '科目编码', required: true },
    { value: 'originalCurrency', label: '原币', required: currencyRequired },
    { value: 'originalAmount', label: '原币金额', required: currencyRequired }
  ]
  if (form?.purpose && form.purpose !== 'CASH_FLOW') {
    fields.push({ value: 'combination', label: '完整辅助组合', required: Object.values(form.combination).some(Boolean) })
  }
  if (requiresNegativeEvidence.value) {
    fields.push(...sourceFields.map(field => ({ ...field, required: true })),
      { value: 'componentKeys', label: '区间组成', required: true })
  }
  return fields
})

type EvidenceKind = 'negative' | 'transfer' | 'annual'
type EvidenceField = { value: MigrationSupplementEvidenceColumn; label: string; required?: boolean }

function evidenceDraft(): EvidenceDraft {
  return { id: ++nextEvidenceRowId, originalText: '', columns: {} }
}

function sourceEvidenceForm(kind: EvidenceKind, label: string, row: EvidenceDraft, form: Editor) {
  const parsed = parseOriginalRow(row.originalText)
  const hasOriginalCurrency = Boolean(originalCell('originalCurrency'))
  const hasOriginalAmount = Boolean(originalCell('originalAmount'))
  const fields: EvidenceField[] = [
    ...sourceFields,
    { value: 'objectCode', label: form.purpose === 'CASH_FLOW' ? '现金流项目' : '科目编码' },
    { value: 'functionalCurrency', label: '本位币' },
    { value: 'originalCurrency', label: '原币', required: hasOriginalCurrency }
  ]

  if (kind === 'negative') {
    fields.push(
      { value: 'recordType', label: '原记录类型' },
      { value: 'recordStatus', label: '原记录生效状态' },
      { value: 'postingDate', label: '实际发生日' },
      { value: 'purpose', label: '用途' },
      { value: 'metricCode', label: '指标' },
      { value: 'direction', label: '方向' },
      { value: 'functionalAmount', label: '本位币金额' },
      { value: 'originalAmount', label: '原币金额', required: hasOriginalAmount },
      { value: 'combination', label: '完整辅助组合', required: form.purpose !== 'CASH_FLOW' && Object.values(form.combination).some(Boolean) }
    )
    const typeHeader = row.columns.recordType
    const recordType = parsed && typeHeader ? parsed.values[parsed.headers.indexOf(typeHeader)] : undefined
    if (recordType && !['ORIGINAL', '原单'].includes(recordType)) {
      fields.push({ value: 'originalObjectKey', label: '所指原单标识' }, { value: 'originalLineKey', label: '所指原单行标识' })
    }
  } else {
    fields.push(
      { value: 'sourceRevision', label: '原件版次', required: false },
      { value: 'subjectVersionCode', label: '科目版本' },
      { value: 'combination', label: '科目总额或完整辅助组合' }
    )
    if (kind === 'transfer') {
      fields.push(
        { value: 'transferDate', label: '转入时点' },
        { value: 'direction', label: '余额方向' },
        { value: 'functionalAmount', label: '转入本位币金额' }
      )
      if (hasOriginalCurrency) fields.push({ value: 'originalAmount', label: '转入原币金额', required: false })
    } else {
      fields.push(
        { value: 'businessYear', label: '原账套财政年度' },
        { value: 'fiscalYearStart', label: '原账套实际年初' },
        { value: 'rangeStart', label: '统计起始日' },
        { value: 'rangeEnd', label: '统计截止日' },
        { value: 'metricCode', label: '指标' },
        { value: 'population', label: '全部发生额范围' },
        { value: 'debitAmount', label: '本位币借方累计' },
        { value: 'creditAmount', label: '本位币贷方累计' }
      )
      if (hasOriginalAmount) {
        fields.push({ value: 'originalDebitAmount', label: '原币借方累计' }, { value: 'originalCreditAmount', label: '原币贷方累计' })
      }
    }
  }
  return { kind, label, row, parsed, fields }
}

const evidenceForms = computed(() => {
  const form = editor.value
  if (!form) return []
  const forms = requiresNegativeEvidence.value
    ? form.negativeRows.map((row, index) => sourceEvidenceForm('negative', `原件记录 ${index + 1}`, row, form))
    : []
  if (form.purpose === 'LEDGER_YTD' && form.includeOpeningEvidence) {
    forms.push(sourceEvidenceForm('transfer', '原账套转入余额对账', form.transferRow, form),
      sourceEvidenceForm('annual', '原账套本年累计对账', form.annualRow, form))
  }
  return forms
})

function addNegativeRow() {
  if (!canEdit.value || pendingSave.value || mutationBusy.value || !requiresNegativeEvidence.value) return
  editor.value?.negativeRows.push(evidenceDraft())
}

function removeNegativeRow(id: number) {
  const rows = editor.value?.negativeRows
  if (!canEdit.value || pendingSave.value || mutationBusy.value || !rows || rows.length <= 2) return
  const index = rows.findIndex(row => row.id === id)
  if (index >= 0) rows.splice(index, 1)
}

function sourceEvidenceInput(proof: ReturnType<typeof sourceEvidenceForm>): MigrationSupplementEvidenceRow {
  const { row, parsed, label, fields } = proof
  if (!parsed || row.originalText.length > 65_536) throw new Error(`${label}须包含一行表头及一行原件记录。`)
  const columns: MigrationSupplementEvidenceRow['columns'] = {}
  for (const field of fields) {
    const header = row.columns[field.value]
    if (!header && field.required === false) continue
    if (!header || !parsed.headers.includes(header) || header.length > 256) {
      throw new Error(`请选择${label}中${field.label}所在的原件列。`)
    }
    if (Object.values(columns).includes(header)) throw new Error(`${label}中的同一原件列只能用于一个字段。`)
    columns[field.value] = header
  }
  return { originalText: row.originalText, columns }
}

function currentSession() {
  const storage = window.localStorage
  const login = storage.getItem('fms_login_instance')
  const { changing, generation } = tenantQueryContext
  if (!props.tenant || storage.getItem('fms_tenant') !== props.tenant || !login || !storage.getItem('fms_token')
    || changing || isCrossTenantSession(storage) || !hasStoredPermission('balance:view')) return null
  return { tenant: props.tenant, login, source: storage.getItem('fms_auth_source'), generation }
}

const scope = computed(currentSession)
const canManage = computed(() => scope.value !== null && hasStoredPermission('balance:manage'))
const canEdit = computed(() => canManage.value && !props.sealed)

function sameSession(expected: NonNullable<ReturnType<typeof currentSession>>) {
  const session = currentSession()
  return scope.value === expected && session !== null && session.generation === expected.generation
    && session.tenant === expected.tenant && session.login === expected.login && session.source === expected.source
}

function clearEditor() {
  editor.value = undefined
  mutationError.value = ''
  pendingSave.value = undefined
  mutationBusy.value = false
}

function closeEditor() {
  if (!editorVisible.value && !pendingSave.value) clearEditor()
}

watch(scope, value => {
  request?.abort()
  request = undefined
  loading.value = false
  page.value = undefined
  cursor.value = undefined
  loadError.value = ''
  purpose.value = ''
  recoveredResult.value = ''
  editorVisible.value = false
  clearEditor()
  if (value) void load()
}, { immediate: true, flush: 'sync' })

onBeforeUnmount(() => {
  request?.abort()
  request = undefined
  editorVisible.value = false
  clearEditor()
})

async function load(next?: string) {
  const expected = scope.value
  if (!expected) return
  request?.abort()
  const pending = new AbortController()
  request = pending
  const selected = purpose.value
  // 明细及覆盖只属于发起查询的本企会话和用途，切换或撤权后不能恢复旧页。
  const current = () => request === pending && purpose.value === selected && sameSession(expected)
  page.value = undefined
  cursor.value = next
  loadError.value = ''
  loading.value = true
  try {
    const result = await listMigrationSupplements({ purpose: selected || undefined, cursor: next }, pending.signal)
    if (current()) page.value = result
  } catch (error) {
    if (current()) loadError.value = getApiErrorMessage(error, '读取余额迁移用途累计失败。')
  } finally {
    if (request === pending) {
      request = undefined
      loading.value = false
    }
  }
}

function purposeLabel(value: MigrationSupplementPurpose) {
  return purposes.find(option => option.value === value)?.label ?? '-'
}

function coverageLabel(value: string | undefined) {
  if (value === 'NOT_PROVIDED') return '未提供'
  return '覆盖待核'
}

function directionLabel(value: string) {
  if (value === 'DEBIT') return '借方'
  if (value === 'CREDIT') return '贷方'
  return value || '-'
}

function amountLabel(value: string | null, currency: string | null) {
  if (value == null) return '-'
  const amount = props.exactAmounts ? value : formatLedgerAmount(value)
  return `${amount.replace(/\B(?=(\d{3})+\.)/g, ',')}${currency ? ` ${currency}` : ''}`
}

function originalAmountLabel(item: MigrationSupplementItem) {
  if (item.originalAmount !== null) return amountLabel(item.originalAmount, item.originalCurrency)
  const status = item.basis?.evidence.originalCurrencyStatus
  if (status === 'NOT_APPLICABLE') return '不适用'
  if (status === 'NOT_PROVIDED') return item.originalCurrency ? `未提供金额（${item.originalCurrency}）` : '未提供'
  return '-'
}

function sourceLabel(item: MigrationSupplementItem) {
  const source = item.basis?.evidence
  return [source?.sourceNamespace, source?.sourceLedgerKey, source?.sourceObjectKey, source?.sourceLineKey]
    .filter(Boolean).join(' · ') || '-'
}

function valuesFor(dimension: string) {
  return (props.dimensionValues[dimension] || []).filter(value => value.enabled && value.tenantCode === props.tenant)
}

function openEditor(item?: MigrationSupplementItem) {
  const selected = page.value
  const active = scope.value
  if (!selected || !active || !sameSession(active) || !canEdit.value || pendingSave.value || editorVisible.value) return
  const source = item?.basis?.evidence
  if (item && (!selected.items.includes(item) || source?.kind !== 'RECONCILED_ORIGINAL_ROW')) return
  editor.value = {
    supplementId: item?.supplementId ?? null,
    migrationId: selected.migrationId,
    revision: selected.revision,
    purpose: item?.purpose ?? (purpose.value || ''),
    businessYear: item ? String(item.businessYear) : '',
    subjectId: source?.stableSubjectId ?? '',
    sourceNamespace: source?.sourceNamespace ?? '',
    sourceLedgerKey: source?.sourceLedgerKey ?? '',
    sourceObjectKey: source?.sourceObjectKey ?? '',
    sourceLineKey: source?.sourceLineKey ?? '',
    combination: Object.fromEntries((source?.combination || []).map(member => [member.dimCode, member.valueId])),
    currencyStatus: source?.originalCurrencyStatus ?? '',
    originalText: '',
    columns: {},
    negativeRows: [evidenceDraft(), evidenceDraft()],
    includeOpeningEvidence: false,
    transferRow: evidenceDraft(),
    annualRow: evidenceDraft()
  }
  mutationError.value = ''
  editorVisible.value = true
}

function sourceAmount(text: string) {
  // 原文本身保留正号和前导零，提交只规范十进制文本，完全避开浮点与显示舍入。
  const match = /^([+-]?)([0-9]+)(?:\.([0-9]+))?$/.exec(text)
  if (!match) return null
  const integer = match[2].replace(/^0+(?=\d)/, '')
  const fraction = match[3] ?? ''
  if (integer.length > 12 || /[1-9]/.test(fraction.slice(6))) return null
  return `${match[1] === '-' ? '-' : ''}${integer}${fraction ? `.${fraction.slice(0, 6)}` : ''}`
}

function negativeAmount(text: string) {
  return text.startsWith('-') && /[1-9]/.test(text)
}

function saveInput(): MigrationSupplementSaveRequest {
  const form = editor.value
  if (!form?.purpose || !form.currencyStatus || !/^[0-9]{1,4}$/.test(form.businessYear)
    || Number(form.businessYear) < 1 || sourceFields.some(field => !form[field.value].trim())) {
    throw new Error('请填写用途、业务年度、原币情况和完整的原系统来源。')
  }
  const row = originalRow.value
  if (!row) throw new Error('请提供带表头的一条原始累计记录。')
  const columns: MigrationSupplementSaveRequest['basis']['columns'] = {}
  for (const field of activeColumns.value) {
    const header = form.columns[field.value]
    if (!header && !field.required) continue
    if (!header || !row.headers.includes(header)) throw new Error(`请选择${field.label}所在的原记录列。`)
    if (Object.values(columns).includes(header)) throw new Error('同一原记录列只能用于一个字段。')
    columns[field.value] = header
  }
  const cell = (column: MigrationSupplementColumn) => originalCell(column, columns)
  const metricCode = cell('metricCode')
  const rangeStart = cell('rangeStart')
  const rangeEnd = cell('rangeEnd')
  const functionalCurrency = cell('functionalCurrency')
  const functionalAmount = sourceAmount(cell('functionalAmount'))
  const originalCurrency = cell('originalCurrency') || null
  const sourceOriginalAmount = cell('originalAmount')
  const originalAmount = sourceOriginalAmount ? sourceAmount(sourceOriginalAmount) : null
  const rawDirection = cell('direction')
  const direction = rawDirection === '借' || rawDirection === '借方' ? 'DEBIT'
    : rawDirection === '贷' || rawDirection === '贷方' ? 'CREDIT' : rawDirection
  const originalPurpose = cell('purpose')
  if (![form.purpose, purposeLabel(form.purpose)].includes(originalPurpose)) {
    throw new Error('原记录中的用途与所选用途不一致。')
  }
  if (!metricCode || !direction || !functionalCurrency || functionalAmount === null
    || (sourceOriginalAmount && (originalAmount === null || !originalCurrency))
    || (form.currencyStatus === 'PROVIDED' && originalAmount === null)
    || (form.currencyStatus !== 'PROVIDED' && originalAmount !== null)
    || (form.currencyStatus === 'NOT_APPLICABLE' && originalCurrency !== null)) {
    throw new Error('请核对原记录中的指标、方向、币种和金额，金额最多保留六位小数。')
  }
  const date = /^[1-9][0-9]{3}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])$/
  if (!date.test(rangeStart) || !date.test(rangeEnd) || rangeStart > rangeEnd) {
    throw new Error('请核对原记录中的累计区间，日期须为年-月-日且起始日不晚于截止日。')
  }
  const basis: MigrationSupplementSaveRequest['basis'] = {
    kind: 'RECONCILED_ORIGINAL_ROW',
    sourceNamespace: form.sourceNamespace,
    sourceLedgerKey: form.sourceLedgerKey,
    sourceObjectKey: form.sourceObjectKey,
    sourceLineKey: form.sourceLineKey,
    originalCurrencyStatus: form.currencyStatus,
    originalText: form.originalText,
    columns
  }
  // 仅提交本次显示的原件与列映射。关系、金额及范围由服务端核验，重试保留初次提交的完整输入。
  const proofs = evidenceForms.value
  if (requiresNegativeEvidence.value) {
    basis.negativeEvidence = { rows: proofs.filter(proof => proof.kind === 'negative').map(sourceEvidenceInput) }
  }
  const transfer = proofs.find(proof => proof.kind === 'transfer')
  const annual = proofs.find(proof => proof.kind === 'annual')
  if (transfer && annual) {
    basis.openingEvidence = { transferRow: sourceEvidenceInput(transfer), annualRow: sourceEvidenceInput(annual) }
  }
  if (form.purpose === 'CASH_FLOW') {
    // 现金流项目取自原记录的实际项目列，服务端按当前建账准则及本企目录核对。
    basis.cashFlowItemKey = cell('objectCode')
    if (!basis.cashFlowItemKey) throw new Error('原记录未提供现金流项目编码。')
  } else {
    const subject = selectableSubjects.value.find(candidate => candidate.stableSubjectId === form.subjectId)
    if (!subject || subject.subjectCode !== cell('objectCode')) throw new Error('所选本企科目与原记录的科目编码不一致。')
    basis.stableSubjectId = subject.stableSubjectId
    basis.subjectVersionCode = subject.versionCode
    basis.combination = Object.entries(form.combination).filter(([, valueId]) => Boolean(valueId))
      .map(([dimCode, valueId]) => ({ dimCode, valueId }))
    if (basis.combination.some(member => !valuesFor(member.dimCode).some(value =>
      (value.valueId || value.id) === member.valueId))) throw new Error('所选辅助组合已不可用，请重新核对。')
  }
  return {
    operationId: crypto.randomUUID(), expectedMigrationId: form.migrationId, expectedRevision: form.revision,
    supplementId: form.supplementId, purpose: form.purpose, metricCode, businessYear: Number(form.businessYear),
    rangeStart, rangeEnd, direction, functionalCurrency, originalCurrency, functionalAmount, originalAmount, basis
  }
}

async function submit() {
  if (!canEdit.value || mutationBusy.value || pendingSave.value) return
  try {
    await runSave(saveInput())
  } catch (error) {
    mutationError.value = error instanceof Error ? error.message : '请检查原始记录和各项字段。'
  }
}

async function runSave(payload: MigrationSupplementSaveRequest, readback = false) {
  const active = scope.value
  if (!active || !sameSession(active) || !hasStoredPermission('balance:manage') || mutationBusy.value
    || (!readback && !canEdit.value)) return
  const retrying = pendingSave.value === payload
  pendingSave.value = payload
  mutationBusy.value = true
  mutationError.value = ''
  const current = () => sameSession(active) && pendingSave.value === payload && hasStoredPermission('balance:manage')
    && editorVisible.value
  try {
    // 结果不明时沿原操作键查询或原样重试，避免新请求造成重复累计。
    const result = await (readback ? getMigrationSupplementOperation(payload.operationId) : saveMigrationSupplement(payload))
    if (!current()) return
    if (result.operationId !== payload.operationId || (payload.supplementId && payload.supplementId !== result.supplementId)) {
      throw new Error('无法核实原提交结果。')
    }
    pendingSave.value = undefined
    editorVisible.value = false
    if (readback) {
      const item = result.item
      recoveredResult.value = `${purposeLabel(item.purpose)} · ${item.rangeStart} 至 ${item.rangeEnd} · 原金额 ${item.functionalAmount} ${item.functionalCurrency} · 原修订 ${result.revision}`
    }
    ElMessage.success(result.changed ? '迁移累计已保存。' : '核对结果与已保存记录一致。')
    await load()
  } catch (error) {
    if (!current()) return
    const status = isAxiosError(error) ? error.response?.status : undefined
    if (!readback && !retrying && status !== undefined && status >= 400 && status < 500 && status !== 408) {
      pendingSave.value = undefined
      mutationError.value = getApiErrorMessage(error, '迁移累计未保存，请核对后重试。')
      if (status === 409) void load()
    } else {
      mutationError.value = readback
        ? '尚未取得原提交结果，可稍后查询或重试原提交。'
        : '暂未核实保存结果，请查询或重试原提交。'
    }
  } finally {
    if (sameSession(active)) mutationBusy.value = false
  }
}
</script>

<style scoped>
h3 {
  margin: 0;
  font-size: 16px;
}

.purpose-filter {
  width: 150px;
}

.coverage-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 12px;
}

.supplement-pagination {
  justify-content: flex-end;
  margin-top: 12px;
}

.recovered-result {
  margin-bottom: 12px;
}

.supplement-heading {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.supplement-fields {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(180px, 100%), 1fr));
  gap: 8px 12px;
  width: 100%;
}

.supplement-fields label > .el-select {
  display: block;
}

.evidence-form {
  min-inline-size: 0;
  margin: 0 0 16px;
  border: 1px solid var(--el-border-color);
  border-radius: var(--el-border-radius-base);
}

.evidence-help {
  margin: 8px 0 12px;
  color: var(--el-text-color-secondary);
  overflow-wrap: anywhere;
}

.operation-key {
  overflow-wrap: anywhere;
}
</style>
