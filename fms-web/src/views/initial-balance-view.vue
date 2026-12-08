<template>
  <section class="page-stack">
    <div class="page-header">
      <div>
        <h2>期初余额</h2>
        <p>录入首个会计期间的科目期初余额，支持导入、粘贴、导出、试算和封存。</p>
        <p class="period-line">期初期间：{{ initialPeriodReady ? enabledPeriodCode : '待核' }}</p>
        <p v-if="initialPeriodReady && bookkeeping" class="period-line">
          {{ bookkeeping.accountingStandard === 'small' ? '小企业会计准则' : '企业会计准则' }} ·
          建账财政年度 {{ bookkeeping.bookStartFiscalYear }} ·
          明细起始月 {{ bookkeeping.bookStartPeriod }} ·
          {{ bookkeeping.migrationMode === 'BALANCE_MIGRATION' ? '余额迁移' : '完整历史迁移' }}
        </p>
      </div>
      <div class="button-row action-wrap">
        <el-tooltip :content="addBalanceDisabledReason" placement="top" :disabled="!addBalanceDisabledReason">
          <span>
            <el-button type="primary" :disabled="!!addBalanceDisabledReason" @click="openAdd">添加科目余额</el-button>
          </span>
        </el-tooltip>
        <el-dropdown :disabled="sealed || !initialPeriodReady" @command="downloadTemplate">
          <el-button :disabled="sealed || !initialPeriodReady">模板下载</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="excel">Excel 模板</el-dropdown-item>
              <el-dropdown-item command="csv">CSV 模板</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button :disabled="sealed || !initialPeriodReady" @click="openImportDialog">导入</el-button>
        <el-dropdown :disabled="!initialPeriodReady" @command="exportFile">
          <el-button :disabled="!initialPeriodReady">导出</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="excel">Excel</el-dropdown-item>
              <el-dropdown-item command="csv">CSV</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button type="primary" :disabled="!initialPeriodReady" @click="runTrial">试算平衡</el-button>
        <el-tooltip v-if="!sealed" :content="sealDisabledReason" :disabled="!sealDisabledReason" placement="top">
          <span><el-button type="success" :disabled="!canSeal" @click="sealYear">封存</el-button></span>
        </el-tooltip>
        <el-button v-else type="warning" :disabled="!initialPeriodReady" @click="unsealYear">反封存</el-button>
        <el-button type="danger" plain :disabled="sealed || !initialPeriodReady" @click="clearYear">批量清空</el-button>
        <input ref="fileInputRef" class="hidden-input" type="file" accept=".csv,.xlsx" @change="handleFileChange" />
      </div>
    </div>

    <el-alert
      v-if="loadError"
      class="page-alert"
      type="error"
      show-icon
      :closable="false"
      :title="loadError"
    />

    <div class="summary-grid">
      <div class="summary-item">
        <span>当前筛选借方合计</span>
        <strong>{{ initialPeriodReady ? formatMoney(summary.debitTotal) : '待核' }}</strong>
      </div>
      <div class="summary-item">
        <span>当前筛选贷方合计</span>
        <strong>{{ initialPeriodReady ? formatMoney(summary.creditTotal) : '待核' }}</strong>
      </div>
      <div class="summary-item">
        <span>差额</span>
        <strong>{{ initialPeriodReady ? formatMoney(summary.difference) : '待核' }}</strong>
      </div>
      <div class="summary-item">
        <span>状态</span>
        <div v-if="initialPeriodReady" class="tag-line">
          <el-tag :type="summary.balanced ? 'success' : 'danger'">{{ summary.balanced ? '筛选结果平衡' : '筛选结果不平衡' }}</el-tag>
          <el-tag :type="sealed ? 'warning' : 'info'">{{ sealed ? '已封存' : '未封存' }}</el-tag>
          <el-tag :type="trialed ? 'success' : 'info'">{{ trialed ? '已试算' : '未试算' }}</el-tag>
        </div>
        <el-tag v-else type="info">待核</el-tag>
      </div>
    </div>

    <el-form class="filter-bar" :inline="true" :model="filters">
      <el-form-item label="年度">
        <el-input-number v-model="filters.year" :min="1" :max="9999" controls-position="right" />
      </el-form-item>
      <el-form-item label="科目类别">
        <el-select v-model="filters.category" clearable class="filter-select" placeholder="全部">
          <el-option label="全部" value="" />
          <el-option v-for="category in categories" :key="category" :label="category" :value="category" />
        </el-select>
      </el-form-item>
      <el-form-item label="关键词">
        <el-input v-model.trim="filters.keyword" clearable placeholder="科目编码或名称" />
      </el-form-item>
      <el-form-item label="辅助明细">
        <el-select v-model="filters.auxiliaryStatus" clearable class="filter-select" placeholder="全部">
          <el-option label="全部" value="" />
          <el-option label="无辅助明细" value="无" />
          <el-option label="有辅助明细" value="已拆分" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-checkbox v-model="showExactAmounts">显示精确金额</el-checkbox>
      </el-form-item>
      <el-form-item>
        <el-button @click="resetFilters">重置</el-button>
        <el-button type="primary" @click="loadBalances">查询</el-button>
      </el-form-item>
    </el-form>

    <el-table v-loading="loading" :data="rows" border row-key="subjectCode" empty-text="暂无期初余额数据">
      <el-table-column prop="subjectCode" label="科目编码" width="130" />
      <el-table-column label="科目名称" min-width="210">
        <template #default="{ row }">
          <span :style="{ paddingLeft: `${Math.max(row.level - 1, 0) * 18}px` }">{{ row.subjectName }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="category" label="科目类别" width="110" />
      <el-table-column label="余额方向" width="100">
        <template #default="{ row }">{{ row.balanceDirection || '—' }}</template>
      </el-table-column>
      <el-table-column label="期初借方金额" width="150" align="right">
        <template #default="{ row }">
          <el-input v-if="inlineEdit && inlineEdit.row === row && row.balanceDirection === '借'"
            v-model="inlineEdit.amount" inputmode="decimal" aria-label="期初借方金额"
            :disabled="saving" @focus="selectAmount" @keyup.enter="submitInlineBalance" />
          <span v-else :class="{ 'parent-balance': !row.leaf }">{{ formatMoney(row.debitAmount) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="期初贷方金额" width="150" align="right">
        <template #default="{ row }">
          <el-input v-if="inlineEdit && inlineEdit.row === row && row.balanceDirection === '贷'"
            v-model="inlineEdit.amount" inputmode="decimal" aria-label="期初贷方金额"
            :disabled="saving" @focus="selectAmount" @keyup.enter="submitInlineBalance" />
          <span v-else :class="{ 'parent-balance': !row.leaf }">{{ formatMoney(row.creditAmount) }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="auxiliaryStatus" label="辅助明细" width="130" />
      <el-table-column prop="initialDate" label="期初日期" width="120">
        <template #default="{ row }">{{ row.initialDate || '-' }}</template>
      </el-table-column>
      <el-table-column prop="remark" label="备注" min-width="160" />
      <el-table-column label="操作" width="270" fixed="right">
        <template #default="{ row }">
          <div class="row-actions">
            <template v-if="inlineEdit && inlineEdit.row === row">
              <el-button size="small" type="primary" :loading="saving" @click="submitInlineBalance">保存</el-button>
              <el-button size="small" :disabled="saving" @click="inlineEdit = null">取消</el-button>
            </template>
            <template v-else>
              <el-button v-if="canEditBalance(row) && !hasAuxiliaryDetails(row)" size="small" :disabled="saving" @click="openInlineBalance(row)">改金额</el-button>
              <el-button size="small" :disabled="!canEditBalance(row) || saving" @click="openEdit(row)">编辑</el-button>
              <el-button v-if="row.leaf && (hasAuxiliaryDetails(row) || canEditBalance(row))" size="small"
                :disabled="!initialPeriodReady || saving" @click="openDetails(row)">明细</el-button>
              <el-button size="small" type="danger" plain :disabled="!canEditBalance(row) || saving" @click="clearBalance(row)">清空</el-button>
            </template>
          </div>
        </template>
      </el-table-column>
    </el-table>

    <InitialBalanceMigrationSupplements
      v-if="initialPeriodReady && bookkeeping?.migrationMode === 'BALANCE_MIGRATION'
        && enabledPeriodCode === bookkeeping.bookStartPeriod"
      :tenant="tenantCode()"
      :exact-amounts="showExactAmounts"
      :sealed="sealed"
      :subjects="subjects"
      :dimension-types="enabledDimensionTypes"
      :dimension-values="dimensionValues"
    />

    <el-dialog v-model="addVisible" title="添加科目余额" width="760px">
      <el-form ref="addFormRef" :model="addForm" :rules="editRules" :disabled="saving" label-width="120px">
        <el-form-item label="科目">
          <el-select
            v-model="addingSubjectCode"
            class="form-control"
            filterable
            placeholder="请输入科目编码或名称"
          >
            <el-option
              v-for="subject in addableSubjects"
              :key="subject.subjectCode"
              :label="`${subject.subjectCode} ${subject.subjectName}`"
              :value="subject.subjectCode"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="余额方向">
          <el-input :model-value="addingSubject?.direction || ''" class="form-control" disabled />
        </el-form-item>
        <el-form-item v-if="!addForm.combinations.length" label="期初金额" prop="amount">
          <el-input v-model="addForm.amount" inputmode="decimal" class="form-control" @focus="selectAmount" />
        </el-form-item>
        <el-form-item label="期初日期" prop="initialDate">
          <el-input v-model="addForm.initialDate" class="form-control" disabled />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model.trim="addForm.remark" type="textarea" :rows="2" />
        </el-form-item>
        <el-form-item label="辅助组合">
          <InitialBalanceCombinationEditor v-model="addForm.combinations" :dimensions="enabledDimensionTypes"
            :values="dimensionValues" :disabled="saving" />
        </el-form-item>
      </el-form>
      <template #footer>
        <button type="button" class="el-button" @click="addVisible = false"><span>取消</span></button>
        <button
          type="button"
          class="el-button el-button--primary"
          :disabled="!addingSubjectCode || saving"
          @click="submitAddBalance"
        >
          <span>保存</span>
        </button>
      </template>
    </el-dialog>

    <el-dialog v-model="editVisible" :title="editingRow ? `编辑期初余额：${editingRow.subjectCode}` : '编辑期初余额'" width="620px">
      <el-form ref="editFormRef" :model="editForm" :rules="editRules" :disabled="saving" label-width="120px">
        <el-form-item label="科目">
          <el-input :model-value="editingRow ? `${editingRow.subjectCode} ${editingRow.subjectName}` : ''" disabled />
        </el-form-item>
        <el-form-item label="余额方向">
          <el-input :model-value="editingRow?.balanceDirection || ''" class="form-control" disabled />
        </el-form-item>
        <el-form-item label="期初金额" prop="amount">
          <el-input v-model="editForm.amount" :disabled="Boolean(editingRow && hasAuxiliaryDetails(editingRow))" inputmode="decimal"
            class="form-control" @focus="selectAmount" />
        </el-form-item>
        <el-form-item label="期初日期" prop="initialDate">
          <el-input v-model="editForm.initialDate" class="form-control" disabled />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model.trim="editForm.remark" type="textarea" :rows="3" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitEdit">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="detailVisible" :title="detailRow ? `辅助明细：${detailRow.subjectCode}` : '辅助明细'" width="760px">
      <template v-if="detailRow?.details.length">
        <el-alert type="info" :closable="false" title="旧明细缺少完整组合关系。" />
        <el-table :data="detailRow.details" border class="legacy-details">
          <el-table-column prop="dimensionName" label="原维度" />
          <el-table-column prop="dimensionValue" label="原维度值" />
          <el-table-column prop="debitAmount" label="原借方金额" />
          <el-table-column prop="creditAmount" label="原贷方金额" />
          <el-table-column prop="remark" label="备注" />
        </el-table>
      </template>
      <InitialBalanceCombinationEditor v-if="detailCombinations.length || (detailRow && canEditBalance(detailRow))"
        v-model="detailCombinations" :dimensions="enabledDimensionTypes"
        :values="dimensionValues" :disabled="saving || !detailRow || !canEditBalance(detailRow)" />
      <template #footer>
        <el-button @click="detailVisible = false">关闭</el-button>
        <el-button v-if="detailRow && canEditBalance(detailRow)" type="primary" :loading="saving"
          @click="submitDetails">保存组合</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="pasteVisible" title="导入期初余额" width="760px">
      <el-alert
        type="info"
        :closable="false"
        title="支持上传 Excel/CSV 文件，也可以直接粘贴 CSV 内容。期初日期为空时自动使用总账启用期间开始日期；填写不一致会导入失败。"
      />
      <div class="import-actions">
        <el-button :disabled="sealed" @click="chooseFile">选择文件导入</el-button>
      </div>
      <el-input
        v-model="pasteContent"
        type="textarea"
        :rows="10"
        placeholder="字段示例：科目编码,余额方向,金额,期初日期,备注&#10;1001,借,100.00,,日期为空自动使用启用期间开始日期&#10;1002,贷,200.00,2026-01-01,期初余额导入"
      />
      <template #footer>
        <el-button @click="pasteVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitPaste">导入</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="resultVisible" title="导入结果" width="680px">
      <div class="result-summary">
        <el-tag type="success">成功 {{ importResult.successCount }}</el-tag>
        <el-tag :type="importResult.failureCount > 0 ? 'danger' : 'info'">失败 {{ importResult.failureCount }}</el-tag>
      </div>
      <el-table :data="importResult.errors" border empty-text="无失败行">
        <el-table-column prop="rowNumber" label="行号" width="90" />
        <el-table-column prop="message" label="错误原因" min-width="360" />
      </el-table>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import {
  clearInitialBalances,
  deleteInitialBalance,
  downloadInitialBalanceTemplate,
  exportInitialBalances,
  getApiErrorMessage,
  importInitialBalances,
  listAuxiliaryTypes,
  listAuxiliaryValues,
  listAccountingSubjects,
  listInitialBalances,
  pasteInitialBalancesCsv,
  saveInitialBalance,
  sealInitialBalances,
  trialInitialBalances,
  unsealInitialBalances,
  type AccountingSubject,
  type AuxiliaryType,
  type AuxiliaryValue,
  type InitialBalanceCombinationInput,
  type InitialBalanceImportResult,
  type InitialBalanceList,
  type InitialBalanceRow,
  type InitialBalanceSummary
} from '../api/p1'
import { downloadFile } from '../utils/download'
import { formatLedgerAmount } from '../utils/ledger-print'
import { hasStoredPermission } from '../utils/stored-permission'
import { tenantQueryContext } from '../utils/tenant-query-context'
import InitialBalanceCombinationEditor from './initial-balance-combination-editor.vue'
import InitialBalanceMigrationSupplements from './initial-balance-migration-supplements.vue'

const currentYear = new Date().getFullYear()
const rows = ref<InitialBalanceRow[]>([])
const subjects = ref<AccountingSubject[]>([])
const dimensionTypes = ref<AuxiliaryType[]>([])
const dimensionValues = ref<Record<string, AuxiliaryValue[]>>({})
const summary = ref<InitialBalanceSummary>({ debitTotal: '0', creditTotal: '0', difference: '0', balanced: true })
const loading = ref(false)
let balanceLoadSequence = 0
let disposed = false
const saving = ref(false)
const loadError = ref('')
const sealed = ref(false)
const trialed = ref(false)
const enabledPeriodCode = ref('')
const bookkeeping = ref<InitialBalanceList['bookkeeping']>()
const editVisible = ref(false)
const addVisible = ref(false)
const detailVisible = ref(false)
const pasteVisible = ref(false)
const resultVisible = ref(false)
const editingRow = ref<InitialBalanceRow | null>(null)
const inlineEdit = ref<{ row: InitialBalanceRow; amount: string } | null>(null)
const addingSubjectCode = ref('')
const detailRow = ref<InitialBalanceRow | null>(null)
const editFormRef = ref<FormInstance>()
const addFormRef = ref<FormInstance>()
const fileInputRef = ref<HTMLInputElement>()
const pasteContent = ref('')
const importResult = ref<InitialBalanceImportResult>({ successCount: 0, failureCount: 0, errors: [], importedRows: [] })

const filters = ref({
  year: currentYear,
  category: '',
  keyword: '',
  auxiliaryStatus: ''
})
const showExactAmounts = ref(false)

const editForm = ref({
  amount: '',
  initialDate: '',
  remark: ''
})

const addForm = ref({
  amount: '',
  initialDate: '',
  remark: '',
  combinations: [] as InitialBalanceCombinationInput[]
})

const detailCombinations = ref<InitialBalanceCombinationInput[]>([])

const editRules: FormRules = {
  amount: [{ required: true, whitespace: true, message: '请输入期初金额', trigger: 'change' }],
  initialDate: [{ required: true, message: '请选择期初日期', trigger: 'change' }]
}

const categories = computed(() => Array.from(new Set(subjects.value.map((subject) => subject.category))).filter(Boolean))
const enabledDimensionTypes = computed(() => dimensionTypes.value.filter((type) => type.enabled))
const initialPeriodReady = computed(() => !loading.value && !loadError.value
  && /^[1-9][0-9]{3}-(0[1-9]|1[0-2])$/.test(enabledPeriodCode.value)
  && Number(enabledPeriodCode.value.slice(0, 4)) === filters.value.year)
const canSeal = computed(() => initialPeriodReady.value && trialed.value && summary.value.balanced && !sealed.value)
const sealDisabledReason = computed(() => {
  if (!initialPeriodReady.value) return '请先核对当前年度的期初期间'
  if (sealed.value) return ''
  if (!trialed.value) return '请先执行试算平衡'
  if (!summary.value.balanced) return '试算不平衡，不能封存'
  return ''
})

function selectAmount(event: FocusEvent) {
  ;(event.target as HTMLInputElement | null)?.select()
}
const enteredSubjectCodes = computed(() => new Set(rows.value.map((row) => row.subjectCode)))
const addableSubjects = computed(() =>
  subjects.value
    .filter((subject) => subject.leaf && subject.enabled && !enteredSubjectCodes.value.has(subject.subjectCode))
    .sort((left, right) => left.subjectCode.localeCompare(right.subjectCode))
)
const addingSubject = computed(() => addableSubjects.value.find(subject => subject.subjectCode === addingSubjectCode.value))
const addBalanceDisabledReason = computed(() => {
  if (!hasStoredPermission('balance:manage')) return '无权维护期初余额。'
  if (!initialPeriodReady.value) return '请先核对当前年度的期初期间。'
  if (sealed.value) {
    return '期初余额已封存，不能继续添加科目余额。'
  }
  if (addableSubjects.value.length === 0) {
    return '当前没有可添加的启用末级科目。'
  }
  return ''
})

function tenantCode() {
  return window.localStorage.getItem('fms_tenant') || ''
}

function currentBalanceEditContext() {
  const tenant = tenantCode()
  const year = filters.value.year
  const generation = tenantQueryContext.generation
  const instance = window.localStorage.getItem('fms_login_instance')
  return {
    tenant, year,
    isCurrent: () => !disposed && !tenantQueryContext.changing && generation === tenantQueryContext.generation
      && instance === window.localStorage.getItem('fms_login_instance')
      && tenant === tenantCode() && year === filters.value.year
  }
}

async function loadBalances() {
  const sequence = ++balanceLoadSequence
  const context = currentBalanceEditContext()
  const { tenant, year } = context
  const { category, keyword, auxiliaryStatus } = filters.value
  const current = () => sequence === balanceLoadSequence && context.isCurrent()
  inlineEdit.value = null
  detailVisible.value = false
  detailRow.value = null
  loading.value = true
  enabledPeriodCode.value = ''
  bookkeeping.value = undefined
  loadError.value = ''
  try {
    const [result, subjectTree] = await Promise.all([
      listInitialBalances({
        tenantCode: tenant, year, category, keyword, auxiliaryStatus
      }),
      listAccountingSubjects(tenant, year)
    ])
    if (!current()) return
    if (result.tenantCode !== tenant || result.year !== year
        || !/^[1-9][0-9]{3}-(0[1-9]|1[0-2])$/.test(result.enabledPeriodCode)
        || Number(result.enabledPeriodCode.slice(0, 4)) !== year) {
      throw new Error('期初期间与当前企业、年度不一致')
    }
    const options = await loadAuxiliaryOptions(tenant)
    if (!current()) return
    rows.value = result.rows
    subjects.value = subjectTree.subjects
    summary.value = result.summary
    sealed.value = result.sealed
    trialed.value = result.trialed
    enabledPeriodCode.value = result.enabledPeriodCode
    bookkeeping.value = result.bookkeeping
    dimensionTypes.value = options.types
    dimensionValues.value = options.values
  } catch (error) {
    if (!current()) return
    rows.value = []
    subjects.value = []
    enabledPeriodCode.value = ''
    loadError.value = getApiErrorMessage(error, '期初余额加载失败')
  } finally {
    if (sequence === balanceLoadSequence) loading.value = false
  }
}

async function loadAuxiliaryOptions(tenant: string) {
  const types = (await listAuxiliaryTypes(tenant)).filter((type) => type.enabled)
  const entries = await Promise.all(types.map(async (type) => {
    const valueList = await listAuxiliaryValues(tenant, type.dimCode)
    return [type.dimCode, valueList.values.filter((value) => value.enabled)] as const
  }))
  return { types, values: Object.fromEntries(entries) }
}

function resetFilters() {
  filters.value = {
    year: currentYear,
    category: '',
    keyword: '',
    auxiliaryStatus: ''
  }
  loadBalances()
}

function enabledPeriodStartDate() {
  return initialPeriodReady.value ? `${enabledPeriodCode.value}-01` : ''
}

function openAdd() {
  addingSubjectCode.value = ''
  addForm.value = {
    amount: '',
    initialDate: enabledPeriodStartDate(),
    remark: '',
    combinations: []
  }
  addVisible.value = true
}

function combinationPayload(combinations: InitialBalanceCombinationInput[]): InitialBalanceCombinationInput[] {
  return combinations.map(group => ({
    amount: group.amount,
    items: group.items.map(({ dimTypeId, valueId }) => ({ dimTypeId, valueId }))
  }))
}

async function submitAddBalance() {
  if (saving.value || !hasStoredPermission('balance:manage') || sealed.value) return
  if (!addingSubject.value) {
    ElMessage.error('请选择要添加的启用末级科目')
    return
  }
  const context = currentBalanceEditContext()
  const code = addingSubjectCode.value
  const form = addForm.value
  const payload = {
    tenantCode: context.tenant,
    year: context.year,
    amount: form.combinations.length ? undefined : form.amount,
    initialDate: form.initialDate,
    remark: form.remark,
    combinations: combinationPayload(form.combinations)
  }
  saving.value = true
  try {
    const valid = await addFormRef.value?.validate().catch(() => false)
    if (!valid || !context.isCurrent() || !addVisible.value || addingSubjectCode.value !== code
        || addForm.value !== form || !addingSubject.value || !initialPeriodReady.value
        || !hasStoredPermission('balance:manage') || sealed.value) return
    await saveInitialBalance(code, payload)
    if (!context.isCurrent()) return
    ElMessage.success('期初余额已保存')
    addVisible.value = false
    await loadBalances()
  } catch (error) {
    if (context.isCurrent()) ElMessage.error(getApiErrorMessage(error, '期初余额保存失败'))
  } finally {
    saving.value = false
  }
}

function canEditBalance(row: InitialBalanceRow) {
  return !tenantQueryContext.changing && initialPeriodReady.value && hasStoredPermission('balance:manage')
    && !sealed.value && row.editable && Boolean(row.balanceDirection)
    && row.year === filters.value.year && row.tenantCode === tenantCode()
}

function amountOf(row: InitialBalanceRow) {
  return String(row.balanceDirection === '贷' ? row.creditAmount : row.debitAmount)
}

function hasAuxiliaryDetails(row: InitialBalanceRow) {
  return row.details.length > 0 || Boolean(row.combinations?.length)
}

function openInlineBalance(row: InitialBalanceRow) {
  if (!canEditBalance(row) || hasAuxiliaryDetails(row) || saving.value) return
  inlineEdit.value = { row, amount: amountOf(row) }
}

async function submitInlineBalance() {
  const edit = inlineEdit.value
  if (!edit || saving.value || !canEditBalance(edit.row) || hasAuxiliaryDetails(edit.row)) return
  if (!edit.amount.trim()) {
    ElMessage.error('请输入期初金额')
    return
  }
  const context = currentBalanceEditContext()
  if (!context.isCurrent()) return
  saving.value = true
  try {
    await saveInitialBalance(edit.row.subjectCode, {
      tenantCode: edit.row.tenantCode,
      year: edit.row.year,
      amount: edit.amount
    })
    if (!context.isCurrent()) return
    ElMessage.success('期初余额已保存')
    await loadBalances()
  } catch (error) {
    if (context.isCurrent()) ElMessage.error(getApiErrorMessage(error, '期初余额保存失败'))
  } finally {
    saving.value = false
  }
}

function openEdit(row: InitialBalanceRow) {
  if (!canEditBalance(row) || saving.value) return
  editingRow.value = row
  editForm.value = {
    amount: amountOf(row),
    initialDate: row.initialDate || enabledPeriodStartDate(),
    remark: row.remark || ''
  }
  editVisible.value = true
}

async function submitEdit() {
  const row = editingRow.value
  if (!row || !canEditBalance(row) || saving.value) return
  const context = currentBalanceEditContext()
  const { amount, initialDate, remark } = editForm.value
  saving.value = true
  try {
    const valid = await editFormRef.value?.validate().catch(() => false)
    if (!valid || !context.isCurrent() || !editVisible.value || editingRow.value !== row || !canEditBalance(row)) return
    await saveInitialBalance(row.subjectCode, {
      tenantCode: row.tenantCode,
      year: row.year,
      amount, initialDate, remark
    })
    if (!context.isCurrent()) return
    ElMessage.success('期初余额已保存')
    editVisible.value = false
    await loadBalances()
  } catch (error) {
    if (context.isCurrent()) ElMessage.error(getApiErrorMessage(error, '期初余额保存失败'))
  } finally {
    saving.value = false
  }
}

function openDetails(row: InitialBalanceRow) {
  if (!initialPeriodReady.value || !row.leaf || (!hasAuxiliaryDetails(row) && !canEditBalance(row))) return
  detailRow.value = row
  detailCombinations.value = (row.combinations || []).map(group => ({
    amount: group.amountText,
    items: group.items.map(item => ({ ...item }))
  }))
  detailVisible.value = true
}

async function submitDetails() {
  const row = detailRow.value
  if (!row || !canEditBalance(row) || saving.value) return
  const context = currentBalanceEditContext()
  if (!context.isCurrent()) return
  saving.value = true
  try {
    await saveInitialBalance(row.subjectCode, {
      tenantCode: row.tenantCode,
      year: row.year,
      amount: detailCombinations.value.length ? undefined : amountOf(row),
      combinations: combinationPayload(detailCombinations.value)
    })
    if (!context.isCurrent()) return
    ElMessage.success('辅助组合已保存')
    detailVisible.value = false
    await loadBalances()
  } catch (error) {
    if (context.isCurrent()) ElMessage.error(getApiErrorMessage(error, '辅助组合保存失败'))
  } finally {
    saving.value = false
  }
}

async function clearBalance(row: InitialBalanceRow) {
  await ElMessageBox.confirm(`确认清空科目“${row.subjectCode} ${row.subjectName}”的期初余额？`, '清空期初余额', {
    confirmButtonText: '清空',
    cancelButtonText: '取消',
    type: 'warning'
  })
  try {
    await deleteInitialBalance(tenantCode(), filters.value.year, row.subjectCode)
    ElMessage.success('期初余额已清空')
    await loadBalances()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '清空失败'))
  }
}

async function downloadTemplate(format: 'csv' | 'excel') {
  try {
    const file = await downloadInitialBalanceTemplate(format)
    const fileName = await downloadFile(file)
    ElMessage.success(`${fileName} 已开始下载`)
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '模板下载失败'))
  }
}

function chooseFile() {
  fileInputRef.value?.click()
}

async function handleFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  saving.value = true
  try {
    importResult.value = await importInitialBalances({ tenantCode: tenantCode(), year: filters.value.year, file })
    pasteVisible.value = false
    resultVisible.value = true
    await loadBalances()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '导入失败'))
  } finally {
    input.value = ''
    saving.value = false
  }
}

function openImportDialog() {
  pasteContent.value = ''
  pasteVisible.value = true
}

async function submitPaste() {
  if (!pasteContent.value.trim()) {
    ElMessage.warning('请先选择文件或粘贴导入内容')
    return
  }
  saving.value = true
  try {
    importResult.value = await pasteInitialBalancesCsv({
      tenantCode: tenantCode(),
      year: filters.value.year,
      content: pasteContent.value
    })
    pasteVisible.value = false
    resultVisible.value = true
    await loadBalances()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '导入失败'))
  } finally {
    saving.value = false
  }
}

async function exportFile(format: 'csv' | 'excel') {
  try {
    const file = await exportInitialBalances({
      tenantCode: tenantCode(),
      year: filters.value.year,
      format,
      category: filters.value.category,
      keyword: filters.value.keyword,
      auxiliaryStatus: filters.value.auxiliaryStatus
    })
    const fileName = await downloadFile(file)
    ElMessage.success(`已导出当前筛选结果：${fileName}`)
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '导出失败'))
  }
}

async function runTrial() {
  try {
    const result = await trialInitialBalances(tenantCode(), filters.value.year)
    summary.value = {
      debitTotal: result.debitTotal,
      creditTotal: result.creditTotal,
      difference: result.difference,
      balanced: result.balanced
    }
    sealed.value = result.sealed
    trialed.value = result.trialed
    ElMessage.success(result.balanced ? '试算平衡' : '试算不平衡')
    await loadBalances()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '试算失败'))
  }
}

async function sealYear() {
  await ElMessageBox.confirm('封存后期初余额将只读，确认封存？', '封存期初余额', {
    confirmButtonText: '封存',
    cancelButtonText: '取消',
    type: 'warning'
  })
  try {
    const result = await sealInitialBalances({ tenantCode: tenantCode(), year: filters.value.year })
    sealed.value = result.sealed
    trialed.value = result.trialed
    ElMessage.success('期初余额已封存')
    await loadBalances()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '封存失败'))
  }
}

async function unsealYear() {
  await ElMessageBox.confirm('确认反封存期初余额？', '反封存', {
    confirmButtonText: '反封存',
    cancelButtonText: '取消',
    type: 'warning'
  })
  try {
    const result = await unsealInitialBalances({ tenantCode: tenantCode(), year: filters.value.year })
    sealed.value = result.sealed
    trialed.value = result.trialed
    ElMessage.success('期初余额已反封存')
    await loadBalances()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '反封存失败'))
  }
}

async function clearYear() {
  await ElMessageBox.confirm('确认清空本年度全部期初余额？', '批量清空', {
    confirmButtonText: '清空',
    cancelButtonText: '取消',
    type: 'warning'
  })
  try {
    await clearInitialBalances({ tenantCode: tenantCode(), year: filters.value.year })
    ElMessage.success('本年度期初余额已清空')
    await loadBalances()
  } catch (error) {
    ElMessage.error(getApiErrorMessage(error, '批量清空失败'))
  }
}

function formatMoney(value: string | number) {
  return showExactAmounts.value ? String(value) : formatLedgerAmount(value).replace(/\B(?=(\d{3})+\.)/g, ',')
}

onMounted(loadBalances)
onBeforeUnmount(() => { disposed = true })
</script>

<style scoped>
.parent-balance {
  color: var(--el-text-color-secondary);
}
.action-wrap {
  justify-content: flex-end;
  max-width: 760px;
}

.hidden-input {
  display: none;
}

.period-line {
  margin-top: 4px;
  color: #475569;
}

.legacy-details {
  margin: 10px 0;
}

.summary-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(160px, 1fr));
  gap: 12px;
}

.summary-item {
  border: 1px solid #dfe5ef;
  border-radius: 6px;
  background: #fff;
  padding: 14px 16px;
  min-height: 78px;
}

.summary-item span {
  display: block;
  color: #64748b;
  font-size: 13px;
  margin-bottom: 10px;
}

.summary-item strong {
  font-size: 22px;
  color: #111827;
}

.tag-line {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.filter-select {
  width: 150px;
}

.form-control {
  width: 100%;
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.row-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.result-summary {
  display: flex;
  gap: 8px;
  margin-bottom: 12px;
}

.import-actions {
  margin: 12px 0;
}

@media (max-width: 900px) {
  .summary-grid {
    grid-template-columns: repeat(2, minmax(160px, 1fr));
  }
}
</style>
